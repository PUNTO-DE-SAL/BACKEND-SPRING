package team.upao.dev.integration;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.converter.SimpleMessageConverter;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;
import team.upao.dev.integrations.culqi.dto.CulqiOrderRequestDto;

import java.lang.reflect.Type;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class SalesFlowTest extends PostgresTest {
    private static final String PASSWORD = "Prueba1!xyz";
    private static final int ENTRADA = 1;   // S/ 5
    private static final int BEBIDA = 4;    // S/ 3
    private static final int SEGUNDO = 6;   // S/ 10

    private final HttpClient http = HttpClient.newHttpClient();
    private final ObjectMapper json = new ObjectMapper();

    @Autowired JdbcTemplate db;
    @Autowired PasswordEncoder encoder;
    @Value("${local.server.port}") int port;

    private String admin, cajero, mesero;

    record Response(int status, String text, JsonNode body) {}

    @BeforeEach
    void setUp() throws Exception {
        for (String table : List.of("vouchers", "payments", "product_order", "order_employee", "orders", "cash_shift", "tokens")) {
            db.update("DELETE FROM " + table);
        }
        db.update("UPDATE tables SET status = 'AVAILABLE'");
        db.update("UPDATE inventory SET quantity = 100000");
        db.update("UPDATE product SET price = CASE id WHEN 1 THEN 5 WHEN 4 THEN 3 ELSE 10 END WHERE id IN (1, 4, 6)");
        db.update("UPDATE \"user\" SET password = ?, is_active = true WHERE username = 'admin'", encoder.encode(PASSWORD));

        admin = login("admin").at("/tokens/accessToken").asString();
        cajero = staff("CAJERO");
        mesero = staff("MESERO");
    }

    // ── Sesión y permisos ────────────────────────────────────────────

    @Test
    void onlyAdministratorsCanRegisterUsers() throws Exception {
        assertEquals(401, call("POST", "/auth/register", signup("intruso", "ADMINISTRADOR"), null).status());
        assertEquals(403, call("POST", "/auth/register", signup("intruso", "ADMINISTRADOR"), cajero).status());
    }

    @Test
    void invalidTokenGets401AndWrongRole403() throws Exception {
        assertEquals(401, call("GET", "/payments", null, null).status());
        assertEquals(401, call("GET", "/payments", null, "no.es.valido").status());
        assertEquals(403, call("GET", "/payments", null, mesero).status());
        assertEquals(200, call("GET", "/payments", null, cajero).status());
    }

    @Test
    void sessionsAreIndependentAndLogoutRevokesRefresh() throws Exception {
        JsonNode first = login("test_cajero").get("tokens");
        JsonNode second = login("test_cajero").get("tokens");

        String renewed = refresh(first).body().get("accessToken").asString();
        assertEquals(200, call("GET", "/payments", null, renewed).status());

        call("POST", "/auth/logout", null, renewed);
        assertEquals(401, call("GET", "/payments", null, renewed).status());
        assertEquals(401, refresh(first).status());

        assertEquals(200, call("GET", "/payments", null, second.get("accessToken").asString()).status());
        assertEquals(200, refresh(second).status());
    }

    @Test
    void refreshTokenCannotBeUsedAsAccessTokenNorTheOppositeWay() throws Exception {
        JsonNode tokens = login("test_cajero").get("tokens");
        assertEquals(401, call("GET", "/payments", null, tokens.get("refreshToken").asString()).status());
        assertEquals(401, call("POST", "/auth/refresh-token",
                "{\"refreshToken\":\"" + tokens.get("accessToken").asString() + "\"}", null).status());
    }

    @Test
    void disabledUserLosesAccess() throws Exception {
        JsonNode tokens = login("test_cajero").get("tokens");
        db.update("UPDATE \"user\" SET is_active = false WHERE username = 'test_cajero'");

        assertEquals(401, call("GET", "/payments", null, tokens.get("accessToken").asString()).status());
        assertEquals(401, refresh(tokens).status());
        assertEquals(400, call("POST", "/auth/login", credentials("test_cajero"), null).status());
    }

    @Test
    void passwordChangeClosesOtherSessions() throws Exception {
        JsonNode other = login("test_cajero").get("tokens");
        Response changed = call("PATCH", "/profile/password",
                "{\"currentPassword\":\"" + PASSWORD + "\",\"newPassword\":\"" + PASSWORD + "\",\"confirmPassword\":\"" + PASSWORD + "\"}", cajero);
        assertTrue(changed.status() < 300, changed.text());
        assertEquals(401, refresh(other).status());
        assertEquals(200, call("GET", "/payments", null, cajero).status());
    }

    @Test
    void rolesMatchTheScreensThatUseThem() throws Exception {
        for (String path : List.of("/products-types", "/menu-diario/hoy", "/pensionistas/activos")) {
            assertEquals(200, call("GET", path, null, mesero).status(), path);
        }
        assertEquals(403, call("POST", "/products-types", "{\"name\":\"X\"}", mesero).status());
        assertEquals(403, call("GET", "/inventory", null, mesero).status());
        assertEquals(403, call("DELETE", "/products/" + ENTRADA, null, mesero).status());
        assertEquals(403, call("GET", "/employees", null, cajero).status());

        Response options = call("GET", "/employees/options", null, cajero);
        assertEquals(200, options.status(), options.text());
        assertTrue(options.body().get(0).has("jobName"));
        assertFalse(options.text().contains("salary"));
    }

    // ── Pedidos ──────────────────────────────────────────────────────

    @Test
    void updateIgnoresClientPriceAndStatusAndMergesRepeatedProducts() throws Exception {
        String id = createOrder(1, item(SEGUNDO, 1));
        Response updated = call("PUT", "/orders/" + id, "{\"tableId\":1,\"comment\":\"x\",\"orderStatus\":\"PAID\",\"orderEmployees\":[],\"productOrders\":["
                + "{\"productId\":6,\"quantity\":2,\"unitPrice\":0.01,\"subtotal\":0.02},{\"productId\":6,\"quantity\":1,\"unitPrice\":0.01},"
                + "{\"productId\":4,\"quantity\":1,\"unitPrice\":0.01}]}", mesero);

        assertEquals(200, updated.status(), updated.text());
        assertEquals(33.0, updated.body().get("totalPrice").asDouble());
        assertEquals("PENDING", updated.body().get("orderStatus").asString());
        assertEquals(2, updated.body().get("productOrders").size());
    }

    @Test
    void updateKeepsOriginalPriceAndRejectsReducingServedItems() throws Exception {
        String id = createOrder(1, item(SEGUNDO, 2));
        db.update("UPDATE product SET price = 99 WHERE id = ?", SEGUNDO);
        assertEquals(30.0, update(id, item(SEGUNDO, 3)).body().get("totalPrice").asDouble());

        db.update("UPDATE product_order SET served_quantity = 2 WHERE order_id = ?", id);
        assertEquals(400, update(id, item(SEGUNDO, 1)).status());
        assertEquals(400, update(id, item(BEBIDA, 1)).status());
        assertEquals(400, update(id, item(SEGUNDO, 0)).status());
    }

    @Test
    void stockFollowsTheOrder() throws Exception {
        double initial = stock();
        String id = createOrder(1, item(SEGUNDO, 2), item(BEBIDA, 1));
        double afterTwo = stock();
        assertTrue(afterTwo < initial);

        update(id, item(SEGUNDO, 1), item(BEBIDA, 1));
        assertTrue(stock() > afterTwo);

        assertEquals(403, status(id, "CANCELLED", mesero).status());
        assertEquals(200, status(id, "CANCELLED", cajero).status());
        assertEquals(initial, stock(), 0.001);
        assertEquals("AVAILABLE", tableStatus(1));

        assertEquals(200, status(id, "CANCELLED", cajero).status(), "repetir la cancelación no hace nada");
        assertEquals(409, status(id, "PENDING", cajero).status());
        assertEquals(initial, stock(), 0.001);
    }

    @Test
    void simultaneousOrdersCannotOversell() throws Exception {
        Long inventoryId = db.queryForObject("SELECT inventory_id FROM product_inventory WHERE product_id = ?", Long.class, BEBIDA);
        db.update("UPDATE inventory SET quantity = 3 WHERE id = ?", inventoryId);

        List<Callable<Integer>> calls = IntStream.rangeClosed(1, 6).<Callable<Integer>>mapToObj(table ->
                () -> call("POST", "/orders/create", order(table, item(BEBIDA, 1)), mesero).status()).toList();
        int created = 0;
        try (var pool = Executors.newFixedThreadPool(6)) {
            for (var result : pool.invokeAll(calls)) if (result.get() < 300) created++;
        }

        assertEquals(3, created);
        assertEquals(0.0, db.queryForObject("SELECT quantity FROM inventory WHERE id = ?", Double.class, inventoryId));
    }

    @Test
    void tableStaysOccupiedWhileAnotherOrderIsInProgress() throws Exception {
        String first = createOrder(1, item(SEGUNDO, 1));
        String second = createOrder(1, item(SEGUNDO, 1));
        status(first, "CANCELLED", cajero);
        assertEquals("OCCUPIED", tableStatus(1));
        status(second, "CANCELLED", cajero);
        assertEquals("AVAILABLE", tableStatus(1));
    }

    // ── Cobros ───────────────────────────────────────────────────────

    @Test
    void cashPaymentUsesServerTotalAndMarksOrderPaid() throws Exception {
        db.update("UPDATE product SET price = 10.50 WHERE id = ?", SEGUNDO);
        String id = createOrder(2, item(SEGUNDO, 1));
        assertEquals(409, payCash(id).status(), "todavía no está listo");
        status(id, "READY", mesero);

        Response paid = payCash(id);
        assertEquals(201, paid.status(), paid.text());
        assertEquals(1050, paid.body().get("amount").asInt());
        assertEquals("paid", paid.body().get("state").asString());
        assertTrue(paid.body().get("customer").isNull());
        assertEquals("PAID", orderStatus(id));
        assertEquals("AVAILABLE", tableStatus(2));

        assertEquals(409, payCash(id).status());
        assertEquals(409, status(id, "CANCELLED", cajero).status());
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM payments", Integer.class));
    }

    @Test
    void walletIsPaidOnlyWhenCulqiConfirmsIt() throws Exception {
        String id = readyOrder();
        when(culqiProvider.createOrder(any())).thenAnswer(call -> {
            CulqiOrderRequestDto sent = call.getArgument(0);
            assertEquals(1000, sent.getAmount());
            assertEquals(36, sent.getOrderNumber().length());
            return ResponseEntity.status(201).body(culqi("ord_1", "pending", 1000));
        });

        Response created = createQr(id);
        assertEquals(201, created.status(), created.text());
        assertEquals(id, created.body().get("order_number").asString());
        assertEquals("ord_1", createQr(id).body().get("id").asString());
        verify(culqiProvider, times(1)).createOrder(any());

        // Notificación falsa: dice "paid", pero Culqi responde que sigue pendiente
        doReturn(ResponseEntity.ok((Object) culqi("ord_1", "pending", 1000))).when(culqiProvider).getOrder("ord_1");
        assertEquals(200, webhook("ord_1").status());
        assertEquals("READY", orderStatus(id));

        assertEquals(200, webhook("ord_ajena").status());
        verify(culqiProvider, never()).getOrder("ord_ajena");

        BlockingQueue<String> events = new ArrayBlockingQueue<>(10);
        StompSession session = connect(cajero);
        subscribe(session, "/topic/culqi-order", events);

        doReturn(ResponseEntity.ok((Object) culqi("ord_1", "paid", 1000))).when(culqiProvider).getOrder("ord_1");
        assertEquals(200, webhook("ord_1").status());
        assertEquals("PAID", orderStatus(id));
        assertEquals("paid", db.queryForObject("SELECT state FROM payments", String.class));
        String event = events.poll(5, TimeUnit.SECONDS);
        assertNotNull(event);
        assertTrue(event.contains(id) && event.contains("\"paid\""), event);
        session.disconnect();
    }

    @Test
    void cashReplacesPendingQr() throws Exception {
        String id = readyOrder();
        when(culqiProvider.createOrder(any())).thenReturn(ResponseEntity.status(201).body(culqi("ord_2", "pending", 1000)));
        createQr(id);

        assertEquals(201, payCash(id).status());
        verify(culqiProvider, timeout(3000)).deleteOrder("ord_2");
        assertEquals("CASH", db.queryForObject("SELECT payment_type FROM payments", String.class));
    }

    @Test
    void failedCulqiCheckAsksForRetry() throws Exception {
        String id = readyOrder();
        when(culqiProvider.createOrder(any())).thenReturn(ResponseEntity.status(201).body(culqi("ord_3", "pending", 1000)));
        createQr(id);
        when(culqiProvider.getOrder(anyString())).thenThrow(new java.io.IOException("sin red"));
        assertEquals(502, webhook("ord_3").status());
        assertEquals("READY", orderStatus(id));
    }

    @Test
    void voucherIsLinkedToItsPayment() throws Exception {
        String id = readyOrder();
        long paymentId = payCash(id).body().get("id").asLong();
        when(nubefactClient.sendReceipt(any())).thenReturn(ResponseEntity.ok("{\"serie\":\"B001\",\"numero\":1,\"enlace_del_pdf\":\"http://x\",\"aceptada_por_sunat\":true}"));

        Response sent = call("POST", "/nubefact/receipt", "{\"serie\":\"B001\",\"numero\":1,\"paymentId\":" + paymentId
                + ",\"sunat_transaction\":1,\"cliente_numero_de_documento\":\"12345678\",\"cliente_denominacion\":\"Cliente\",\"cliente_direccion\":\"-\","
                + "\"cliente_email\":\"a@b.com\",\"fecha_de_emision\":\"23-12-2026\",\"total_gravada\":8.47,\"total_igv\":1.53,\"total\":10,\"items\":[]}", cajero);
        assertEquals(200, sent.status(), sent.text());
        assertEquals(paymentId, db.queryForObject("SELECT payment_id FROM vouchers", Long.class));
    }

    // ── Caja y reportes ──────────────────────────────────────────────

    @Test
    void cashShiftExpectsTheCashCollected() throws Exception {
        Long employee = call("GET", "/employees/options", null, cajero).body().get(0).get("id").asLong();
        String open = "{\"employeeId\":" + employee + ",\"initialAmount\":100}";
        JsonNode shift = call("POST", "/shifts/open", open, cajero).body();
        assertEquals(409, call("POST", "/shifts/open", open, cajero).status());

        payCash(readyOrder());
        Response closed = call("PATCH", "/shifts/" + shift.get("id").asLong() + "/close", "{\"finalAmount\":110}", cajero);
        assertEquals(200, closed.status(), closed.text());
        assertEquals(110.0, closed.body().get("expectedAmount").asDouble());
        assertEquals(0.0, closed.body().get("difference").asDouble());
    }

    @Test
    void reportsUseLimaDaysAndSkipFreeStarters() throws Exception {
        String id = createOrder(3, item(SEGUNDO, 1), item(ENTRADA, 3));
        status(id, "READY", mesero);
        payCash(id);
        // 22:00 del 10 de marzo en Lima
        db.update("UPDATE orders SET paid_at = TIMESTAMP '2026-03-11 03:00:00'");
        db.update("UPDATE payments SET paid_at = TIMESTAMP '2026-03-11 03:00:00'");

        String day10 = "?from=2026-03-10&to=2026-03-10", day11 = "?from=2026-03-11&to=2026-03-11";
        JsonNode summary = call("GET", "/reports/summary" + day10, null, admin).body();
        assertEquals(20.0, summary.get("totalRevenue").asDouble());
        assertEquals(20.0, summary.get("totalCashRevenue").asDouble());
        assertEquals(0.0, call("GET", "/reports/summary" + day11, null, admin).body().get("totalRevenue").asDouble());

        Response daily = call("GET", "/reports/daily" + day10, null, admin);
        assertEquals(1, daily.body().size(), daily.text());
        assertTrue(daily.text().contains("2026-03-10") || daily.text().contains("[2026,3,10]"), daily.text());

        double products = 0;
        for (JsonNode row : call("GET", "/reports/top-products" + day10, null, admin).body()) products += row.get("totalRevenue").asDouble();
        assertEquals(20.0, products, 0.001);
    }

    @Test
    void orderIsAssignedToTheLoggedInEmployee() throws Exception {
        JsonNode order = call("POST", "/orders/create", order(1, item(SEGUNDO, 1)), mesero).body();
        assertEquals("MESERO", order.at("/orderEmployees/0/employeeLastname").asString());
    }

    // ── Tiempo real ──────────────────────────────────────────────────

    @Test
    void webSocketRequiresTokenAndClientsCannotForgeEvents() throws Exception {
        assertThrows(Exception.class, () -> connect(null));
        assertThrows(Exception.class, () -> connect("no.es.valido"));

        BlockingQueue<String> events = new ArrayBlockingQueue<>(10);
        StompSession listener = connect(mesero);
        subscribe(listener, "/topic/orders", events);

        StompSession attacker = connect(mesero);
        attacker.send("/topic/orders", "{\"falso\":true}".getBytes(StandardCharsets.UTF_8));
        String id = createOrder(4, item(SEGUNDO, 1));

        String event = events.poll(5, TimeUnit.SECONDS);
        assertNotNull(event);
        assertTrue(event.contains(id), event);
        listener.disconnect();
    }

    // ── Utilidades ───────────────────────────────────────────────────

    private Response call(String method, String path, String body, String token) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api" + path))
                .header("Content-Type", "application/json")
                .method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        if (token != null) request.header("Authorization", "Bearer " + token);
        HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
        String text = response.body();
        JsonNode node = text.startsWith("{") || text.startsWith("[") ? json.readTree(text) : null;
        return new Response(response.statusCode(), text, node);
    }

    private JsonNode login(String username) throws Exception {
        Response response = call("POST", "/auth/login", credentials(username), null);
        assertEquals(200, response.status(), response.text());
        return response.body();
    }

    private Response refresh(JsonNode tokens) throws Exception {
        return call("POST", "/auth/refresh-token", "{\"refreshToken\":\"" + tokens.get("refreshToken").asString() + "\"}", null);
    }

    private String staff(String role) throws Exception {
        String username = "test_" + role.toLowerCase();
        if (db.queryForObject("SELECT COUNT(*) FROM \"user\" WHERE username = ?", Integer.class, username) == 0) {
            Response created = call("POST", "/auth/register", signup(username, role), admin);
            assertTrue(created.status() < 300, created.text());
        }
        db.update("UPDATE \"user\" SET is_active = true, password = ? WHERE username = ?", encoder.encode(PASSWORD), username);
        return login(username).at("/tokens/accessToken").asString();
    }

    private static String credentials(String username) {
        return "{\"username\":\"" + username + "\",\"password\":\"" + PASSWORD + "\"}";
    }

    private static String signup(String username, String job) {
        return "{\"name\":\"Prueba\",\"lastname\":\"" + job + "\",\"username\":\"" + username + "\",\"email\":\"" + username
                + "@test.com\",\"password\":\"" + PASSWORD + "\",\"phone\":\"+519" + String.format("%08d", Math.floorMod(username.hashCode(), 100_000_000)) + "\",\"jobTitle\":\"" + job + "\"}";
    }

    private static String item(int productId, int quantity) {
        return "{\"productId\":" + productId + ",\"quantity\":" + quantity + ",\"unitPrice\":0.01}";
    }

    private static String order(int table, String... items) {
        return "{\"tableId\":" + table + ",\"comment\":\"\",\"orderEmployees\":[],\"productOrders\":[" + String.join(",", items) + "]}";
    }

    private String createOrder(int table, String... items) throws Exception {
        Response response = call("POST", "/orders/create", order(table, items), mesero);
        assertTrue(response.status() < 300, response.text());
        return response.body().get("id").asString();
    }

    private Response update(String id, String... items) throws Exception {
        return call("PUT", "/orders/" + id, order(1, items), mesero);
    }

    private Response status(String id, String status, String token) throws Exception {
        return call("PATCH", "/orders/status", "{\"orderId\":\"" + id + "\",\"status\":\"" + status + "\"}", token);
    }

    private String readyOrder() throws Exception {
        String id = createOrder(5, item(SEGUNDO, 1));
        assertEquals(200, status(id, "READY", mesero).status());
        return id;
    }

    private Response payCash(String orderId) throws Exception {
        return call("POST", "/payments", "{\"orderId\":\"" + orderId + "\",\"paymentType\":\"CASH\",\"amount\":1}", cajero);
    }

    private Response createQr(String orderId) throws Exception {
        return call("POST", "/payments/culqi/createOrder", "{\"amount\":600,\"currencyIsoCode\":\"PEN\",\"description\":\"Pedido de prueba\",\"orderNumber\":\""
                + orderId + "\",\"expirationDate\":\"" + Instant.now().plusSeconds(600).getEpochSecond() + "\",\"confirm\":true,\"clientDetailsRequest\":"
                + "{\"first_name\":\"Ana\",\"last_name\":\"Paz\",\"email\":\"a@b.com\",\"phone_number\":\"987654321\"},\"metadata\":{\"customer_id\":0}}", cajero);
    }

    private Response webhook(String culqiId) throws Exception {
        return call("POST", "/payments/culqi/webhook", "{\"object\":\"event\",\"type\":\"order.status.changed\",\"data\":"
                + json.writeValueAsString(culqi(culqiId, "paid", 1000)) + "}", null);
    }

    private static String culqi(String id, String state, int amount) {
        long now = Instant.now().getEpochSecond();
        return "{\"object\":\"order\",\"id\":\"" + id + "\",\"amount\":" + amount + ",\"currency_code\":\"PEN\",\"description\":\"d\",\"order_number\":\""
                + UUID.randomUUID() + "\",\"state\":\"" + state + "\",\"creation_date\":" + now + ",\"expiration_date\":" + (now + 600)
                + ",\"updated_at\":" + now + ",\"paid_at\":" + ("paid".equals(state) ? now : null) + ",\"qr\":\"qr\",\"url_pe\":\"url\",\"metadata\":{\"customer_id\":0}}";
    }

    private String orderStatus(String id) {
        return db.queryForObject("SELECT order_status FROM orders WHERE id = ?", String.class, id);
    }

    private String tableStatus(int id) {
        return db.queryForObject("SELECT status FROM tables WHERE id = ?", String.class, id);
    }

    private double stock() {
        return db.queryForObject("SELECT SUM(quantity) FROM inventory", Double.class);
    }

    private StompSession connect(String token) throws Exception {
        WebSocketStompClient client = new WebSocketStompClient(new StandardWebSocketClient());
        client.setMessageConverter(new SimpleMessageConverter());
        StompHeaders headers = new StompHeaders();
        if (token != null) headers.add("Authorization", "Bearer " + token);
        return client.connectAsync("ws://localhost:" + port + "/api/ws/websocket", new WebSocketHttpHeaders(), headers,
                new StompSessionHandlerAdapter() {}).get(5, TimeUnit.SECONDS);
    }

    private static void subscribe(StompSession session, String topic, BlockingQueue<String> events) throws Exception {
        session.subscribe(topic, new StompFrameHandler() {
            @Override
            public Type getPayloadType(StompHeaders headers) {
                return byte[].class;
            }

            @Override
            public void handleFrame(StompHeaders headers, Object payload) {
                events.add(new String((byte[]) payload, StandardCharsets.UTF_8));
            }
        });
        // La suscripción no tiene acuse de recibo en el broker simple
        Thread.sleep(300);
    }
}
