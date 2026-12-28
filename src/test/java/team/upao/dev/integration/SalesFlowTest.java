package team.upao.dev.integration;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManagerFactory;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.QueueDispatcher;
import okhttp3.mockwebserver.RecordedRequest;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.messaging.converter.SimpleMessageConverter;
import org.springframework.messaging.simp.stomp.StompFrameHandler;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;
import team.upao.dev.common.utils.BusinessTime;
import team.upao.dev.integrations.culqi.dto.CulqiOrderRequestDto;
import team.upao.dev.integrations.factiliza.dto.DniResponseDto;
import team.upao.dev.vouchers.config.BillingSettings;
import team.upao.dev.vouchers.enums.IgvPlan;
import team.upao.dev.vouchers.enums.VoucherType;
import team.upao.dev.vouchers.service.VoucherService;

import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.core.exception.SdkClientException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Request;
import software.amazon.awssdk.services.s3.model.ListObjectsV2Response;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Object;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Type;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Set;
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
    @Autowired EntityManagerFactory entityManagerFactory;
    @Autowired VoucherService voucherService;
    @Autowired BillingSettings billing;
    @Autowired PasswordEncoder encoder;
    @Value("${local.server.port}") int port;

    private String admin, cajero, mesero, cocinero;

    record Response(int status, String text, JsonNode body) {}

    @BeforeEach
    void setUp() throws Exception {
        NUBEFACT.setDispatcher(new QueueDispatcher());
        while (NUBEFACT.takeRequest(1, TimeUnit.MILLISECONDS) != null) { /* pedidos de la prueba anterior */ }
        for (String table : List.of("vouchers", "payments", "product_order", "order_employee", "orders", "pensionista_consumo",
                "separacion_item", "separacion", "pensionista", "menu_diario_item", "cash_shift", "tokens", "wallet_qr")) {
            db.update("DELETE FROM " + table);
        }
        db.update("DELETE FROM tables WHERE id > 10");
        db.update("UPDATE tables SET status = 'AVAILABLE', is_active = true, number = id::text, capacity = 4, floor = 1");
        db.update("UPDATE inventory SET quantity = 100000, min_stock = 0");
        db.update("UPDATE product SET price = CASE id WHEN 1 THEN 5 WHEN 4 THEN 3 ELSE 10 END WHERE id IN (1, 4, 6)");
        db.update("UPDATE \"user\" SET password = ?, is_active = true WHERE username = 'admin'", encoder.encode(PASSWORD));

        admin = login("admin").at("/tokens/accessToken").asString();
        cajero = staff("CAJERO");
        mesero = staff("MESERO");
        cocinero = staff("COCINERO");
        openShift();
    }

    // ── Velocidad de la pantalla de pedidos ──────────────────────────

    @Test
    void productImagesKeepTheirUrlSoTheBrowserCanReuseThem() throws Exception {
        String url = call("GET", "/products/1", null, mesero).body().at("/imageUrl").asString();
        Thread.sleep(1100); // La firma de S3 lleva la hora en segundos
        assertTrue(url.contains("X-Amz-Expires=86400"), url);
        assertEquals(url, call("GET", "/products/1", null, mesero).body().at("/imageUrl").asString());
    }

    @Test
    void browsersRememberCorsPermission(@Value("${app.cors.allowed-origins}") List<String> origins) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/products"))
                .header("Origin", origins.getFirst()).header("Access-Control-Request-Method", "GET")
                .method("OPTIONS", HttpRequest.BodyPublishers.noBody()).build();
        var response = http.send(request, HttpResponse.BodyHandlers.discarding());
        assertEquals("7200", response.headers().firstValue("Access-Control-Max-Age").orElse(null));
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

        assertEquals(403, cancel(id, mesero).status());
        assertEquals(400, status(id, "CANCELLED", cajero).status(), "falta el motivo");
        assertEquals(200, cancel(id, cajero).status());
        assertEquals(initial, stock(), 0.001);
        assertEquals("AVAILABLE", tableStatus(1));

        assertEquals(200, cancel(id, cajero).status(), "repetir la cancelación no hace nada");
        assertEquals(409, status(id, "PENDING", cocinero).status());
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
    void statusesAdvanceOneByOneAndEachRoleDoesItsPart() throws Exception {
        String id = createOrder(1, item(SEGUNDO, 2));
        assertEquals(409, status(id, "READY", cocinero).status(), "no se salta la preparación");
        assertEquals(409, status(id, "DELIVERED", mesero).status());
        assertEquals(403, status(id, "PREPARING", mesero).status());
        assertEquals(409, serve(id, 1).status());

        assertEquals(200, status(id, "PREPARING", cocinero).status());
        assertEquals(200, serve(id, 1).status());
        assertEquals(200, status(id, "READY", cocinero).status());
        assertEquals(409, status(id, "PREPARING", cocinero).status(), "no se retrocede");
        assertEquals(409, serve(id, -1).status());
        assertEquals(409, payCash(id).status(), "falta entregarlo");

        assertEquals(403, status(id, "DELIVERED", cocinero).status());
        assertEquals(200, status(id, "DELIVERED", mesero).status());
        assertEquals("OCCUPIED", tableStatus(1), "la mesa se libera al cobrar");
        assertEquals(400, status(id, "COMPLETED", mesero).status());
        assertEquals(201, payCash(id).status());
        assertEquals("AVAILABLE", tableStatus(1));
        assertEquals(409, update(id, item(SEGUNDO, 3)).status());
        assertEquals(409, cancel(id, admin).status());
    }

    @Test
    void anOrderKeepsItsTurnUnlessItReturnsToTheKitchen() throws Exception {
        String id = createOrder(1, item(SEGUNDO, 1));
        assertTrue(update(id, item(SEGUNDO, 2)).body().get("returnedToKitchenAt").isNull());
        advance(id, "PREPARING");
        assertTrue(update(id, item(SEGUNDO, 3)).body().get("returnedToKitchenAt").isNull());

        status(id, "READY", cocinero);
        JsonNode returned = update(id, item(SEGUNDO, 4)).body();
        assertEquals("PENDING", returned.get("orderStatus").asString());
        assertTrue(returned.get("returnedToKitchenAt").asString().compareTo(returned.get("createdAt").asString()) > 0);
    }

    @Test
    void addingItemsSendsOnlyTheNewOnesBackToTheKitchen() throws Exception {
        String id = createOrder(1, item(SEGUNDO, 1));
        advance(id, "DELIVERED");

        // Cambiar solo el comentario no lo devuelve a cocina
        assertEquals("DELIVERED", update(id, item(SEGUNDO, 1)).body().get("orderStatus").asString());

        JsonNode reopened = update(id, item(SEGUNDO, 1), item(BEBIDA, 2)).body();
        assertEquals("PENDING", reopened.get("orderStatus").asString());
        for (JsonNode line : reopened.get("productOrders")) {
            assertEquals(line.get("productId").asInt() == SEGUNDO ? 1 : 0, line.get("servedQuantity").asInt());
        }
        assertEquals(409, payCash(id).status());

        // Si se arrepienten de lo nuevo, no queda nada por cocinar
        assertEquals("READY", update(id, item(SEGUNDO, 1)).body().get("orderStatus").asString());
        assertEquals(200, status(id, "DELIVERED", mesero).status());
        assertEquals(201, payCash(id).status());
    }

    @Test
    void cancellingReturnsOnlyWhatWasNotCooked() throws Exception {
        String id = createOrder(1, item(SEGUNDO, 1));
        double cooked = stock();
        advance(id, "DELIVERED");
        update(id, item(SEGUNDO, 1), item(BEBIDA, 1));
        assertTrue(stock() < cooked);

        JsonNode cancelled = cancel(id, cajero).body();
        assertEquals(cooked, stock(), 0.001);
        assertEquals("Se fueron", cancelled.get("cancelReason").asString());
        assertEquals("test_cajero", cancelled.get("cancelledBy").asString());
        assertFalse(cancelled.get("cancelledAt").isNull());
        assertEquals("AVAILABLE", tableStatus(1));

        String cooking = createOrder(1, item(SEGUNDO, 1));
        double before = stock();
        advance(cooking, "PREPARING");
        assertEquals(200, cancel(cooking, cajero).status());
        assertEquals(before, stock(), 0.001);
    }

    @Test
    void aTableHasOnlyOneOpenOrder() throws Exception {
        List<Callable<Integer>> calls = java.util.Collections.nCopies(4,
                () -> call("POST", "/orders/create", order(1, item(SEGUNDO, 1)), mesero).status());
        List<Integer> statuses = new java.util.ArrayList<>();
        try (var pool = Executors.newFixedThreadPool(4)) {
            for (var result : pool.invokeAll(calls)) statuses.add(result.get());
        }
        java.util.Collections.sort(statuses);
        assertEquals(List.of(201, 409, 409, 409), statuses);

        String id = db.queryForObject("SELECT id FROM orders", String.class);
        advance(id, "DELIVERED");
        assertEquals(409, call("POST", "/orders/create", order(1, item(SEGUNDO, 1)), mesero).status());
        payCash(id);
        createOrder(1, item(SEGUNDO, 1));
    }

    private static String takeaway(String name, String... items) {
        return order(1, items).replace("\"tableId\":1", "\"customerName\":\"" + name + "\"");
    }

    @Test
    void aTakeawayOrderGoesThroughTheKitchenAndIsCharged() throws Exception {
        double initial = stock();
        assertEquals(400, call("POST", "/orders/create", takeaway("  ", item(SEGUNDO, 1)), mesero).status(), "falta el nombre");
        assertEquals(400, call("POST", "/orders/create", takeaway("a".repeat(101), item(SEGUNDO, 1)), mesero).status());

        Response created = call("POST", "/orders/create", takeaway(" Rosa ", item(ENTRADA, 2), item(SEGUNDO, 1)), mesero);
        assertEquals(201, created.status(), created.text());
        String id = created.body().get("id").asString();
        assertEquals("PENDING", created.body().get("orderStatus").asString());
        assertEquals("Rosa", created.body().get("customerName").asString());
        assertTrue(created.body().get("tableId").isNull() && created.body().get("separacionId").isNull());
        assertEquals(15.0, created.body().get("totalPrice").asDouble(), "una entrada incluida");
        assertTrue(stock() < initial);

        String table = createOrder(1, item(SEGUNDO, 1));
        assertEquals(Set.of(id), foundOrders("&takeaway=true"));
        assertEquals(Set.of(id, table), foundOrders(""));

        Response renamed = call("PUT", "/orders/" + id, takeaway("Rosa Paz", item(ENTRADA, 2), item(SEGUNDO, 2)), mesero);
        assertEquals(200, renamed.status(), renamed.text());
        assertEquals("Rosa Paz", renamed.body().get("customerName").asString());
        assertEquals(1, renamed.body().get("revision").asInt());

        advance(id, "DELIVERED");
        assertEquals(201, payCash(id).status());
        assertEquals("PAID", orderStatus(id));
        assertEquals(1, call("GET", "/payments?q=rosa", null, cajero).body().get("content").size());
        assertEquals(Set.of(), foundOrders("&takeaway=true&status=PENDING,PREPARING,READY,DELIVERED"));
    }

    @Test
    void aNameHasOnlyOneOpenTakeawayOrder() throws Exception {
        List<Callable<Integer>> calls = java.util.Collections.nCopies(4,
                () -> call("POST", "/orders/create", takeaway("Ana", item(SEGUNDO, 1)), mesero).status());
        List<Integer> statuses = new ArrayList<>();
        try (var pool = Executors.newFixedThreadPool(4)) {
            for (var result : pool.invokeAll(calls)) statuses.add(result.get());
        }
        statuses.sort(null);
        assertEquals(List.of(201, 409, 409, 409), statuses);

        String first = db.queryForObject("SELECT id FROM orders", String.class);
        assertEquals(409, call("POST", "/orders/create", takeaway("ANA", item(SEGUNDO, 1)), mesero).status());
        String luis = call("POST", "/orders/create", takeaway("Luis", item(SEGUNDO, 1)), mesero).body().get("id").asString();
        assertEquals(409, call("PUT", "/orders/" + luis, takeaway("ana", item(SEGUNDO, 1)), mesero).status());

        advance(first, "DELIVERED");
        payCash(first);
        double before = stock();
        String second = call("POST", "/orders/create", takeaway("Ana", item(SEGUNDO, 1)), mesero).body().get("id").asString();
        assertEquals(409, call("DELETE", "/payments/" + paymentOf(first), null, admin).status(), "ese nombre ya tiene otro abierto");
        assertEquals(200, cancel(second, cajero).status());
        assertEquals(before, stock(), 0.001, "cancelar devuelve los insumos");
        assertEquals(200, call("DELETE", "/payments/" + paymentOf(first), null, admin).status());
        assertEquals("DELIVERED", orderStatus(first));
    }

    @Test
    void deletingAPaymentLeavesTheOrderToBeChargedAgain() throws Exception {
        String id = createOrder(1, item(SEGUNDO, 1));
        advance(id, "DELIVERED");
        long payment = payCash(id).body().get("id").asLong();
        String next = createOrder(1, item(SEGUNDO, 1));

        assertEquals(403, call("DELETE", "/payments/" + payment, null, cajero).status());
        assertEquals(409, call("DELETE", "/payments/" + payment, null, admin).status(), "la mesa ya atiende otro pedido");
        assertEquals("PAID", orderStatus(id));
        assertEquals(200, cancel(next, cajero).status());
        assertEquals("AVAILABLE", tableStatus(1));

        assertEquals(200, call("DELETE", "/payments/" + payment, null, admin).status());
        assertEquals("DELIVERED", orderStatus(id));
        assertFalse(db.queryForObject("SELECT paid FROM orders WHERE id = ?", Boolean.class, id));
        assertEquals("OCCUPIED", tableStatus(1));
        assertEquals(201, payCash(id).status());
        assertEquals("AVAILABLE", tableStatus(1));
    }

    // ── Cobros ───────────────────────────────────────────────────────

    @Test
    void cashPaymentUsesServerTotalAndMarksOrderPaid() throws Exception {
        db.update("UPDATE product SET price = 10.50 WHERE id = ?", SEGUNDO);
        String id = createOrder(2, item(SEGUNDO, 1));
        assertEquals(409, payCash(id).status(), "todavía no está entregado");
        advance(id, "DELIVERED");

        Response paid = payCash(id);
        assertEquals(201, paid.status(), paid.text());
        assertEquals(1050, paid.body().get("amount").asInt());
        assertEquals("paid", paid.body().get("state").asString());
        assertTrue(paid.body().get("customer").isNull());
        assertEquals("PAID", orderStatus(id));
        assertEquals("AVAILABLE", tableStatus(2));

        assertEquals(409, payCash(id).status());
        assertEquals(409, cancel(id, cajero).status());
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM payments", Integer.class));
    }

    @Test
    void walletIsPaidOnlyWhenCulqiConfirmsIt() throws Exception {
        String id = deliveredOrder();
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
        assertEquals("DELIVERED", orderStatus(id));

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
        String id = deliveredOrder();
        when(culqiProvider.createOrder(any())).thenReturn(ResponseEntity.status(201).body(culqi("ord_2", "pending", 1000)));
        createQr(id);

        assertEquals(201, payCash(id).status());
        verify(culqiProvider, timeout(3000)).deleteOrder("ord_2");
        assertEquals("CASH", db.queryForObject("SELECT payment_type FROM payments", String.class));
    }

    @Test
    void directWalletPaysTheOrderAndReplacesPendingQr() throws Exception {
        String id = deliveredOrder();
        when(culqiProvider.createOrder(any())).thenReturn(ResponseEntity.status(201).body(culqi("ord_4", "pending", 1000)));
        createQr(id);

        assertEquals(403, pay(id, "PLIN", mesero).status());
        assertEquals("DELIVERED", orderStatus(id));

        Response paid = pay(id, "YAPE", cajero);
        assertEquals(201, paid.status(), paid.text());
        assertEquals("paid", paid.body().get("state").asString());
        assertEquals(1000, paid.body().get("amount").asInt());
        assertEquals("PAID", orderStatus(id));
        assertEquals("YAPE", db.queryForObject("SELECT payment_type FROM payments", String.class));
        verify(culqiProvider, timeout(3000)).deleteOrder("ord_4");
        assertEquals(1, call("GET", "/payments?paymentType=YAPE", null, cajero).body().get("totalElements").asInt());
        assertEquals(0, call("GET", "/payments?paymentType=PLIN", null, cajero).body().get("totalElements").asInt());

        assertEquals(409, pay(id, "PLIN", cajero).status());
    }

    @Test
    void anOrderIsOnlyPaidByRegisteringItsPayment() throws Exception {
        String id = deliveredOrder();
        assertEquals(409, status(id, "PAID", admin).status());
        assertEquals("DELIVERED", orderStatus(id));

        assertEquals(201, payCash(id).status());
        assertEquals("PAID", orderStatus(id));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM payments WHERE state = 'paid'", Integer.class));
    }

    @Test
    void culqiPaymentsCannotBeRegisteredByHand() throws Exception {
        String id = deliveredOrder();
        assertEquals(400, pay(id, "MOBILE_WALLET", cajero).status());
        assertEquals("DELIVERED", orderStatus(id));
    }

    @Test
    void onlyAdministratorsChangeTheWalletQr() throws Exception {
        assertTrue(call("GET", "/payments/wallet-qr/YAPE", null, cajero).body().get("image").isNull());

        String png = walletQr("image/png", new byte[]{(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10});
        assertEquals(403, call("PUT", "/payments/wallet-qr/YAPE", png, cajero).status());
        assertEquals(403, call("GET", "/payments/wallet-qr/YAPE", null, mesero).status());
        assertEquals(200, call("PUT", "/payments/wallet-qr/YAPE", png, admin).status());
        assertEquals(json.readTree(png), call("GET", "/payments/wallet-qr/YAPE", null, cajero).body());

        // Cada app tiene su QR
        assertTrue(call("GET", "/payments/wallet-qr/PLIN", null, cajero).body().get("image").isNull());
        for (String type : List.of("CASH", "MOBILE_WALLET", "OTRO")) {
            assertEquals(400, call("PUT", "/payments/wallet-qr/" + type, png, admin).status());
        }

        // Reemplazar conserva una sola fila
        assertEquals(200, call("PUT", "/payments/wallet-qr/YAPE", png, admin).status());
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM wallet_qr", Integer.class));

        byte[] svg = "<svg/>".getBytes(StandardCharsets.UTF_8);
        for (String invalid : List.of("{}", "{\"image\":\"hola\"}", walletQr("image/svg+xml", svg), walletQr("image/png", svg),
                walletQr("image/png", new byte[1024 * 1024 + 100]))) {
            assertEquals(400, call("PUT", "/payments/wallet-qr/YAPE", invalid, admin).status());
        }
    }

    @Test
    void failedCulqiCheckAsksForRetry() throws Exception {
        String id = deliveredOrder();
        when(culqiProvider.createOrder(any())).thenReturn(ResponseEntity.status(201).body(culqi("ord_3", "pending", 1000)));
        createQr(id);
        when(culqiProvider.getOrder(anyString())).thenThrow(new java.io.IOException("sin red"));
        assertEquals(502, webhook("ord_3").status());
        assertEquals("DELIVERED", orderStatus(id));
    }

    // ── Comprobantes ─────────────────────────────────────────────────

    private static final String ACCEPTED = "{\"aceptada_por_sunat\":true,\"enlace_del_pdf\":\"http://x/1.pdf\",\"sunat_responsecode\":\"0\"}";
    private static final String WAITING = "{\"aceptada_por_sunat\":false,\"enlace_del_pdf\":\"http://x/1.pdf\",\"sunat_responsecode\":null,\"sunat_soap_error\":\"\"}";

    private void nubefactReplies(int status, String body) {
        NUBEFACT.enqueue(new MockResponse().setResponseCode(status).setBody(body).setHeader("Content-Type", "application/json"));
    }

    private void nubefactError(int code) {
        nubefactReplies(400, "{\"errors\":\"motivo " + code + "\",\"codigo\":" + code + "}");
    }

    private JsonNode sentToNubefact() throws Exception {
        RecordedRequest request = NUBEFACT.takeRequest(5, TimeUnit.SECONDS);
        assertNotNull(request, "no se llamó a Nubefact");
        return json.readTree(request.getBody().readUtf8());
    }

    private Response issue(long paymentId, String type, Long customerId) throws Exception {
        return call("POST", "/vouchers", "{\"paymentId\":" + paymentId + ",\"type\":\"" + type + "\",\"customerId\":" + customerId + "}", cajero);
    }

    private long paidOrder(String... items) throws Exception {
        int table = db.queryForObject("SELECT MIN(id) FROM tables WHERE status = 'AVAILABLE'", Integer.class);
        String id = createOrder(table, items);
        advance(id, "DELIVERED");
        return payCash(id).body().get("id").asLong();
    }

    private Response pay(String order, long customer) throws Exception {
        return call("POST", "/payments", "{\"orderId\":\"" + order + "\",\"paymentType\":\"CASH\",\"customerId\":" + customer + "}", cajero);
    }

    private long customer(String document, String address) {
        db.update("DELETE FROM customers WHERE document_number = ?", document);
        Long id = db.queryForObject("INSERT INTO persons (name, lastname, active, created_at, updated_at) VALUES ('Ana', 'Prueba', true, now(), now()) RETURNING id", Long.class);
        db.update("INSERT INTO customers (id, document_number, document_type, complete_address, document_verified) VALUES (?, ?, ?, ?, TRUE)",
                id, document, document.length() == 11 ? "RUC" : "DNI", address);
        return id;
    }

    private String voucherStatus(long id) {
        return db.queryForObject("SELECT status FROM vouchers WHERE id = ?", String.class, id);
    }

    @Test
    void receiptWithoutCustomerChargesOnlyWhatWasPaid() throws Exception {
        long payment = paidOrder(item(SEGUNDO, 1), item(ENTRADA, 2));
        nubefactReplies(200, ACCEPTED);
        Response issued = issue(payment, "RECEIPT", null);
        assertEquals(201, issued.status(), issued.text());
        assertEquals("ACCEPTED", issued.body().get("status").asString());
        assertEquals(payment, issued.body().get("paymentId").asLong());

        JsonNode sent = sentToNubefact();
        assertEquals("generar_comprobante", sent.get("operacion").asString());
        assertEquals(2, sent.get("tipo_de_comprobante").asInt());
        assertEquals("BBB1", sent.get("serie").asString());
        assertEquals(1, sent.get("numero").asInt());
        assertTrue(sent.get("cliente_tipo_de_documento").isString());
        assertEquals("-", sent.get("cliente_tipo_de_documento").asString());
        assertTrue(sent.get("enviar_automaticamente_a_la_sunat").asBoolean());
        assertFalse(sent.get("enviar_automaticamente_al_cliente").asBoolean());
        assertFalse(sent.has("cliente_email"));
        assertEquals(BusinessTime.today().format(DateTimeFormatter.ofPattern("dd-MM-yyyy")), sent.get("fecha_de_emision").asString());

        // La primera entrada va con el segundo; la otra se cobra
        assertEquals(2, sent.get("items").size());
        assertEquals(1, sent.at("/items/1/cantidad").asInt());
        assertEquals(15.0, sent.get("total").asDouble());
        assertEquals(15.0, sent.get("total_gravada").asDouble() + sent.get("total_igv").asDouble(), 0.001);
        double rate = IgvPlan.RESTAURANTE_MYPE.rateOn(BusinessTime.today()).doubleValue();
        assertEquals(rate, sent.get("porcentaje_de_igv").asDouble());
        assertEquals(15 / (1 + rate / 100), sent.get("total_gravada").asDouble(), 0.011);
    }

    @Test
    void paymentHasASingleActiveVoucherAndCannotBeDeleted() throws Exception {
        long payment = paidOrder(item(SEGUNDO, 1));
        nubefactReplies(200, ACCEPTED);
        assertEquals(201, issue(payment, "RECEIPT", null).status());

        Response repeated = issue(payment, "RECEIPT", null);
        assertEquals(409, repeated.status());
        assertTrue(repeated.text().contains("ya tiene un comprobante"), repeated.text());
        Response deleted = call("DELETE", "/payments/" + payment, null, admin);
        assertEquals(409, deleted.status());
        assertTrue(deleted.text().contains("anúlalo"), deleted.text());
    }

    @Test
    void invoiceNeedsRucAndAddress() throws Exception {
        long payment = paidOrder(item(SEGUNDO, 1));
        assertEquals(400, issue(payment, "INVOICE", null).status());
        assertEquals(400, issue(payment, "INVOICE", customer("12345678", "Av. Uno 1")).status());
        assertEquals(400, issue(payment, "INVOICE", customer("20123456789", null)).status());
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM vouchers", Integer.class));

        nubefactReplies(200, WAITING);
        Response issued = issue(payment, "INVOICE", customer("20123456789", "Av. Uno 1"));
        assertEquals("SENT", issued.body().get("status").asString(), issued.text());
        JsonNode sent = sentToNubefact();
        assertEquals("FFF1", sent.get("serie").asString());
        assertEquals(1, sent.get("tipo_de_comprobante").asInt());
        assertEquals("6", sent.get("cliente_tipo_de_documento").asString());
        assertEquals("20123456789", sent.get("cliente_numero_de_documento").asString());
    }

    @Test
    void largeReceiptMustIdentifyTheCustomer() throws Exception {
        long payment = paidOrder(item(SEGUNDO, 70));
        Response rejected = issue(payment, "RECEIPT", null);
        assertEquals(400, rejected.status());
        assertTrue(rejected.text().contains("700"), rejected.text());
        nubefactReplies(200, ACCEPTED);
        assertEquals(201, issue(payment, "RECEIPT", customer("12345678", null)).status());
        assertEquals("1", sentToNubefact().get("cliente_tipo_de_documento").asString());
    }

    @Test
    void rejectedVoucherFreesItsNumber() throws Exception {
        long payment = paidOrder(item(SEGUNDO, 1));
        nubefactError(21);
        Response rejected = issue(payment, "RECEIPT", null);
        assertEquals(400, rejected.status());
        assertTrue(rejected.text().contains("motivo 21"), rejected.text());
        nubefactReplies(200, ACCEPTED);
        assertEquals("1", issue(payment, "RECEIPT", null).body().get("number").asString());
        // El pago sigue intacto: borrar la reserva no lo arrastra
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM payments WHERE id = ?", Integer.class, payment));
    }

    @Test
    void numberTakenOutsideTheSystemIsNotAdopted() throws Exception {
        nubefactError(23);
        Response rejected = issue(paidOrder(item(SEGUNDO, 1)), "RECEIPT", null);
        assertEquals(409, rejected.status());
        assertTrue(rejected.text().contains("BBB1-1 ya existe"), rejected.text());
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM vouchers", Integer.class));
    }

    @Test
    void unansweredVoucherIsCheckedBeforeSendingAgain() throws Exception {
        long payment = paidOrder(item(SEGUNDO, 1));
        nubefactReplies(500, "caído");
        Response pending = issue(payment, "RECEIPT", null);
        assertEquals("PENDING", pending.body().get("status").asString(), pending.text());
        assertEquals("generar_comprobante", sentToNubefact().get("operacion").asString());
        assertEquals(409, issue(payment, "RECEIPT", null).status());
        String refresh = "/vouchers/" + pending.body().get("id").asLong() + "/refresh";

        // La venta siguiente no reutiliza el número en duda
        nubefactReplies(200, ACCEPTED);
        assertEquals("2", issue(paidOrder(item(SEGUNDO, 1)), "RECEIPT", null).body().get("number").asString());
        sentToNubefact();

        // No había llegado: se reenvía con su mismo número
        nubefactError(24);
        nubefactReplies(200, ACCEPTED);
        assertEquals("ACCEPTED", call("POST", refresh, null, cajero).body().get("status").asString());
        assertEquals("consultar_comprobante", sentToNubefact().get("operacion").asString());
        JsonNode resent = sentToNubefact();
        assertEquals("generar_comprobante", resent.get("operacion").asString());
        assertEquals(1, resent.get("numero").asInt());
    }

    @Test
    void unansweredVoucherThatArrivedIsNotSentTwice() throws Exception {
        nubefactReplies(500, "caído");
        long id = issue(paidOrder(item(SEGUNDO, 1)), "RECEIPT", null).body().get("id").asLong();
        sentToNubefact();
        nubefactReplies(200, ACCEPTED.replace("}", ",\"cadena_para_codigo_qr\":\"20|03|BBB1|000001|0.95|10.00|24/12/2026|-|-|\"}"));
        voucherService.refreshWaiting();
        assertEquals("ACCEPTED", voucherStatus(id));
        assertEquals("consultar_comprobante", sentToNubefact().get("operacion").asString());
        assertNull(NUBEFACT.takeRequest(200, TimeUnit.MILLISECONDS));
    }

    @Test
    void unansweredVoucherDoesNotAdoptAnotherSale() throws Exception {
        long payment = paidOrder(item(SEGUNDO, 1));
        nubefactReplies(500, "caído");
        long id = issue(payment, "RECEIPT", null).body().get("id").asLong();
        nubefactReplies(200, ACCEPTED.replace("}", ",\"cadena_para_codigo_qr\":\"20|03|BBB1|000001|8|88.00|24/12/2026|-|-|\"}"));
        assertEquals("REJECTED", call("POST", "/vouchers/" + id + "/refresh", null, cajero).body().get("status").asString());
        nubefactReplies(200, ACCEPTED);
        assertEquals("2", issue(payment, "RECEIPT", null).body().get("number").asString());
    }

    @Test
    void sunatRejectionIsShownAndAllowsAnotherVoucher() throws Exception {
        long payment = paidOrder(item(SEGUNDO, 1));
        nubefactReplies(200, WAITING);
        long id = issue(payment, "RECEIPT", null).body().get("id").asLong();
        nubefactReplies(200, "{\"aceptada_por_sunat\":false,\"sunat_responsecode\":\"2800\",\"sunat_description\":\"Documento errado\"}");
        JsonNode refreshed = call("POST", "/vouchers/" + id + "/refresh", null, cajero).body();
        assertEquals("REJECTED", refreshed.get("status").asString());
        assertEquals("Documento errado", refreshed.get("sunatMessage").asString());
        nubefactReplies(200, ACCEPTED);
        assertEquals("2", issue(payment, "RECEIPT", null).body().get("number").asString());
    }

    @Test
    void managersVoidVouchersAndThenThePaymentCanBeDeleted() throws Exception {
        long payment = paidOrder(item(SEGUNDO, 1));
        nubefactReplies(200, ACCEPTED);
        long id = issue(payment, "RECEIPT", null).body().get("id").asLong();
        sentToNubefact();
        String path = "/vouchers/" + id + "/void";
        assertEquals(403, call("POST", path, "{\"reason\":\"Error\"}", cajero).status());
        assertEquals(400, call("POST", path, "{\"reason\":\" \"}", admin).status());

        // Fuera de plazo: sigue vigente
        nubefactError(22);
        assertEquals(400, call("POST", path, "{\"reason\":\"Error de caja\"}", admin).status());
        assertEquals("ACCEPTED", voucherStatus(id));
        sentToNubefact();

        nubefactReplies(200, "{\"aceptada_por_sunat\":false,\"sunat_ticket_numero\":\"1\"}");
        assertEquals("VOIDING", call("POST", path, "{\"reason\":\"Error de caja\"}", admin).body().get("status").asString());
        JsonNode sent = sentToNubefact();
        assertEquals("generar_anulacion", sent.get("operacion").asString());
        assertEquals("Error de caja", sent.get("motivo").asString());
        assertEquals(409, call("DELETE", "/payments/" + payment, null, admin).status());

        nubefactReplies(200, "{\"aceptada_por_sunat\":true}");
        assertEquals("VOIDED", call("POST", "/vouchers/" + id + "/refresh", null, cajero).body().get("status").asString());
        assertEquals("consultar_anulacion", sentToNubefact().get("operacion").asString());

        assertEquals(200, call("DELETE", "/payments/" + payment, null, admin).status());
        JsonNode kept = call("GET", "/vouchers", null, cajero).body().at("/content/0");
        assertEquals("VOIDED", kept.get("status").asString());
        assertTrue(kept.get("paymentId").isNull());
    }

    @Test
    void simultaneousVouchersNeverShareANumber() throws Exception {
        List<Long> payments = List.of(paidOrder(item(SEGUNDO, 1)), paidOrder(item(SEGUNDO, 1)), paidOrder(item(SEGUNDO, 1)), paidOrder(item(SEGUNDO, 1)));
        payments.forEach(payment -> nubefactReplies(200, ACCEPTED));
        try (var pool = Executors.newFixedThreadPool(4)) {
            List<Callable<Integer>> calls = payments.stream()
                    .<Callable<Integer>>map(payment -> () -> issue(payment, "RECEIPT", null).status()).toList();
            for (var result : pool.invokeAll(calls)) assertEquals(201, result.get());
        }
        assertEquals(List.of("1", "2", "3", "4"), db.queryForList("SELECT number FROM vouchers ORDER BY number", String.class));
    }

    @Test
    void paymentsShowTheirVoucherAndWhichOnesNeedAttention() throws Exception {
        long done = paidOrder(item(SEGUNDO, 1));
        long missing = paidOrder(item(SEGUNDO, 1));
        long stuck = paidOrder(item(SEGUNDO, 1));
        nubefactReplies(200, ACCEPTED);
        assertEquals(201, issue(done, "RECEIPT", null).status());
        sentToNubefact();
        nubefactReplies(500, "");
        assertEquals("PENDING", issue(stuck, "RECEIPT", null).body().get("status").asString());
        sentToNubefact();

        JsonNode payment = call("GET", "/payments/" + done, null, cajero).body();
        assertEquals("ACCEPTED", payment.at("/voucher/status").asString());
        assertEquals("http://x/1.pdf", payment.at("/voucher/pdfUrl").asString());
        assertTrue(call("GET", "/payments/" + missing, null, cajero).body().get("voucher").isNull());

        assertEquals(List.of(missing), withoutVoucher(""));
        assertEquals(List.of(missing), withoutVoucher("&status=paid&paymentType=CASH"));
        assertEquals(List.of(), withoutVoucher("&paymentType=YAPE"));
        assertEquals(3, call("GET", "/payments?limit=50", null, cajero).body().get("totalElements").asInt());

        assertEquals(List.of(stuck), unresolved());
        assertEquals(403, call("GET", "/vouchers/unresolved", null, mesero).status());

        // Un rechazo avisa hasta que se emite otro, y mientras tanto el pago vuelve a figurar sin comprobante
        db.update("UPDATE vouchers SET status = 'REJECTED' WHERE payment_id = ?", stuck);
        assertEquals(List.of(stuck), unresolved());
        assertEquals(Set.of(missing, stuck), Set.copyOf(withoutVoucher("")));
        nubefactReplies(200, ACCEPTED);
        assertEquals(201, issue(stuck, "RECEIPT", null).status());
        sentToNubefact();
        assertEquals(List.of(), unresolved());
        assertEquals("ACCEPTED", call("GET", "/payments/" + stuck, null, cajero).body().at("/voucher/status").asString());
    }

    private List<Long> withoutVoucher(String filters) throws Exception {
        return ids(call("GET", "/payments?limit=50&withoutVoucher=true" + filters, null, cajero).body().get("content"), "id");
    }

    private List<Long> unresolved() throws Exception {
        return ids(call("GET", "/vouchers/unresolved", null, cajero).body(), "paymentId");
    }

    private static List<Long> ids(JsonNode items, String field) {
        List<Long> ids = new java.util.ArrayList<>();
        items.forEach(item -> ids.add(item.get(field).asLong()));
        return ids;
    }

    // ── Búsquedas y filtros ──────────────────────────────────────────

    private long namedCustomer(String name, String lastname, String document) {
        long id = customer(document, null);
        db.update("UPDATE persons SET name = ?, lastname = ? WHERE id = ?", name, lastname, id);
        return id;
    }

    private static String query(String text) {
        return URLEncoder.encode(text, StandardCharsets.UTF_8);
    }

    private List<Long> found(String path) throws Exception {
        Response response = call("GET", path, null, cajero);
        assertEquals(200, response.status(), response.text());
        return ids(response.body().isArray() ? response.body() : response.body().get("content"), "id");
    }

    private Set<String> foundOrders(String filters) throws Exception {
        Response response = call("GET", "/orders?limit=50" + filters, null, mesero);
        assertEquals(200, response.status(), response.text());
        Set<String> ids = new java.util.HashSet<>();
        response.body().get("content").forEach(order -> ids.add(order.get("id").asString()));
        return ids;
    }

    @Test
    void customersAreFoundByAnyPartOfTheirNameOrDocument() throws Exception {
        long jose = namedCustomer("José", "Núñez Páez", "45671230");
        long other = namedCustomer("Zoila", null, "45671239");
        for (String text : List.of("jose", "NUÑEZ", "nunez", "José Núñez", "nunez paez jose", "671230")) {
            assertEquals(List.of(jose), found("/customers/search?q=" + query(text)), text);
        }
        // Dos clientes con las mismas cifras antes daban error
        assertEquals(List.of(jose, other), found("/customers/search?q=4567123"));
        assertEquals(Set.of(jose, other), Set.copyOf(found("/customers/document/4567123")));
        assertEquals(List.of(other), found("/customers/search?q=zoila"));
        assertEquals(List.of(), found("/customers/search?q=" + query("%")));
    }

    @Test
    void productsAreFoundWithoutAccents() throws Exception {
        String original = db.queryForObject("SELECT name FROM product WHERE id = 6", String.class);
        db.update("UPDATE product SET name = 'Ñoquis al Ají Ártico' WHERE id = 6");
        try {
            assertEquals(List.of(6L), found("/products/name-contains/" + query("noquis")));
            assertEquals(List.of(6L), found("/products/name-contains/" + query("ártico")));
        } finally {
            db.update("UPDATE product SET name = ? WHERE id = 6", original);
        }
    }

    @Test
    void paymentFiltersAreCombined() throws Exception {
        long ana = namedCustomer("Anaís", "Ríos", "45671230");
        long first = paidOrder(item(SEGUNDO, 1));
        long second = paidOrder(item(SEGUNDO, 1));
        db.update("UPDATE payments SET customer_id = ? WHERE id = ?", ana, second);
        db.update("UPDATE orders SET table_id = 9 WHERE id = (SELECT order_id FROM payments WHERE id = ?)", second);
        String today = BusinessTime.today().toString(), yesterday = BusinessTime.today().minusDays(1).toString();
        // Las 23:59 de ayer en Lima ya son hoy en UTC
        db.update("UPDATE payments SET created_at = ? WHERE id = ?",
                Timestamp.from(BusinessTime.startOfDay(BusinessTime.today()).minusSeconds(60)), first);

        assertEquals(Set.of(first, second), Set.copyOf(found("/payments?limit=50")));
        assertEquals(List.of(second), found("/payments?q=" + query("rios anais")));
        assertEquals(List.of(second), found("/payments?q=456712"));
        assertEquals(List.of(first), found("/payments?q=" + first));
        assertEquals(List.of(), found("/payments?q=nadie"));
        assertEquals(List.of(second), found("/payments?tableNumber=9"));
        assertEquals(List.of(second), found("/payments?from=" + today));
        assertEquals(List.of(first), found("/payments?to=" + yesterday));
        assertEquals(List.of(first), found("/payments?from=" + yesterday + "&to=" + yesterday));
        assertEquals(List.of(second), found("/payments?q=rios&tableNumber=9&from=" + today + "&to=" + today + "&status=paid&paymentType=CASH&withoutVoucher=true"));
        assertEquals(List.of(), found("/payments?q=rios&tableNumber=1"));
        assertEquals(400, call("GET", "/payments?from=ayer", null, cajero).status());
    }

    @Test
    void paymentsAreFoundByTheCustomerOfTheirVoucher() throws Exception {
        long ana = namedCustomer("Anaís", "Ríos", "45671230");
        long identified = paidOrder(item(SEGUNDO, 1));
        long anonymous = paidOrder(item(SEGUNDO, 1));
        nubefactReplies(200, ACCEPTED);
        assertEquals(201, issue(identified, "RECEIPT", ana).status());
        nubefactReplies(200, ACCEPTED);
        assertEquals(201, issue(anonymous, "RECEIPT", null).status());
        sentToNubefact();
        sentToNubefact();

        assertEquals(List.of(identified), found("/payments?q=rios"));
        assertEquals(List.of(identified), found("/payments?q=45671230"));
        assertEquals(List.of(), found("/payments?q=nadie"));
        assertEquals(Set.of(identified, anonymous), Set.copyOf(found("/payments")));
    }

    @Test
    void orderFiltersAreCombined() throws Exception {
        String cancelled = createOrder(1, item(SEGUNDO, 1));
        assertEquals(200, call("PATCH", "/orders/status", "{\"orderId\":\"" + cancelled + "\",\"status\":\"CANCELLED\",\"reason\":\"Se fueron\"}", cajero).status());
        String open = createOrder(1, item(SEGUNDO, 1)), old = createOrder(2, item(SEGUNDO, 1));
        db.update("UPDATE orders SET created_at = ? WHERE id = ?",
                Timestamp.from(BusinessTime.startOfDay(BusinessTime.today()).minusSeconds(60)), old);
        String today = BusinessTime.today().toString();

        assertEquals(Set.of(cancelled, open, old), foundOrders(""));
        assertEquals(Set.of(cancelled, open), foundOrders("&tableNumber=1"));
        assertEquals(Set.of(open), foundOrders("&tableNumber=1&status=PENDING,PREPARING"));
        assertEquals(Set.of(cancelled), foundOrders("&tableNumber=1&status=CANCELLED"));
        assertEquals(Set.of(open), foundOrders("&status=PENDING&from=" + today + "&to=" + today));
        assertEquals(Set.of(old), foundOrders("&to=" + BusinessTime.today().minusDays(1)));
    }

    @Test
    void vouchersAreFoundByNumberCustomerStatusAndDate() throws Exception {
        long ana = namedCustomer("Anaís", "Ríos", "45671230");
        nubefactReplies(200, ACCEPTED);
        long receipt = issue(paidOrder(item(SEGUNDO, 1)), "RECEIPT", null).body().get("id").asLong();
        nubefactReplies(200, ACCEPTED);
        long named = issue(paidOrder(item(SEGUNDO, 1)), "RECEIPT", ana).body().get("id").asLong();
        db.update("UPDATE vouchers SET status = 'VOIDED', issued_at = ? WHERE id = ?",
                Timestamp.from(BusinessTime.startOfDay(BusinessTime.today()).minusSeconds(60)), receipt);
        String today = BusinessTime.today().toString();

        assertEquals(Set.of(receipt, named), Set.copyOf(found("/vouchers")));
        assertEquals(Set.of(receipt, named), Set.copyOf(found("/vouchers?q=bbb1")));
        for (String text : List.of("BBB1-000002", "bbb1-2", "BBB1 - 2", "2", "0002", "rios", "Anaís", "45671230")) {
            assertEquals(List.of(named), found("/vouchers?q=" + query(text)), text);
        }
        assertEquals(List.of(), found("/vouchers?q=FFF1-2"));
        assertEquals(List.of(receipt), found("/vouchers?status=VOIDED"));
        assertEquals(List.of(named), found("/vouchers?from=" + today));
        assertEquals(List.of(), found("/vouchers?from=" + today + "&status=VOIDED"));
        sentToNubefact();
        sentToNubefact();
    }

    @Test
    void sellsWithoutIgvWithOrWithoutDni() throws Exception {
        Object original = ReflectionTestUtils.getField(billing, "igvPlan");
        String invoices = billing.series(VoucherType.INVOICE);
        try {
            ReflectionTestUtils.setField(billing, "invoiceSeries", "");
            for (IgvPlan plan : List.of(IgvPlan.EXONERADO, IgvPlan.INAFECTO)) {
                ReflectionTestUtils.setField(billing, "igvPlan", plan);
                boolean exempt = plan == IgvPlan.EXONERADO;
                nubefactReplies(200, ACCEPTED);
                Long customer = exempt ? null : customer("12345678", null);
                long payment = paidOrder(item(SEGUNDO, 2));
                assertEquals(409, issue(payment, "INVOICE", customer).status());
                Response issued = issue(payment, "RECEIPT", customer);
                assertEquals(201, issued.status(), issued.text());
                assertEquals(0.0, issued.body().get("totalIgv").asDouble());
                assertEquals(20.0, issued.body().get("total").asDouble());

                JsonNode sent = sentToNubefact();
                assertEquals(20.0, sent.get(exempt ? "total_exonerada" : "total_inafecta").asDouble());
                assertFalse(sent.has("total_gravada") || sent.has("total_igv") || sent.has(exempt ? "total_inafecta" : "total_exonerada"));
                assertEquals(exempt ? 8 : 9, sent.at("/items/0/tipo_de_igv").asInt());
                assertEquals(0.0, sent.at("/items/0/igv").asDouble());
                assertEquals(10.0, sent.at("/items/0/valor_unitario").asDouble());
                assertEquals(20.0, sent.at("/items/0/subtotal").asDouble());
                assertEquals(exempt ? "-" : "1", sent.get("cliente_tipo_de_documento").asString());
            }
            assertEquals(0.0, call("GET", "/vouchers/settings", null, mesero).body().get("igvRate").asDouble());
        } finally {
            ReflectionTestUtils.setField(billing, "igvPlan", original);
            ReflectionTestUtils.setField(billing, "invoiceSeries", invoices);
        }
    }

    @Test
    void everyoneCanReadTheIgvRate() throws Exception {
        Response settings = call("GET", "/vouchers/settings", null, mesero);
        assertEquals(200, settings.status(), settings.text());
        assertTrue(settings.body().get("enabled").asBoolean());
        assertFalse(settings.text().contains("token"));
        assertEquals(401, call("GET", "/vouchers/settings", null, null).status());
        assertEquals(403, call("GET", "/vouchers", null, mesero).status());
    }

    // ── Caja y reportes ──────────────────────────────────────────────

    @Test
    void cashShiftExpectsTheCashCollected() throws Exception {
        assertEquals(409, openShift().status());

        payCash(deliveredOrder());
        // Yape/Plin no entra al cajón
        assertEquals(201, pay(deliveredOrder(), "PLIN", cajero).status());
        Response closed = closeShift("{\"finalAmount\":110}");
        assertEquals(200, closed.status(), closed.text());
        assertEquals(110.0, closed.body().get("expectedAmount").asDouble());
        assertEquals(0.0, closed.body().get("difference").asDouble());
    }

    @Test
    void reportsAddEveryWalletType() throws Exception {
        String culqi = deliveredOrder(), yape = deliveredOrder(), plin = deliveredOrder(), cash = deliveredOrder();
        for (String id : List.of(culqi, yape)) assertEquals(201, pay(id, "YAPE", cajero).status());
        assertEquals(201, pay(plin, "PLIN", cajero).status());
        payCash(cash);
        db.update("UPDATE payments SET payment_type = 'MOBILE_WALLET' WHERE order_id = ?", culqi);
        db.update("UPDATE orders SET paid_at = TIMESTAMP '2026-03-10 18:00:00'");
        db.update("UPDATE payments SET paid_at = TIMESTAMP '2026-03-10 18:00:00'");

        JsonNode summary = call("GET", "/reports/summary?from=2026-03-10&to=2026-03-10", null, admin).body();
        assertEquals(3, summary.get("totalWalletOrders").asInt());
        assertEquals(30.0, summary.get("totalWalletRevenue").asDouble());
        assertEquals(10.0, summary.get("totalCashRevenue").asDouble());
        assertEquals(40.0, summary.get("totalRevenue").asDouble());
    }

    @Test
    void reportsUseLimaDaysAndSkipFreeStarters() throws Exception {
        String id = createOrder(3, item(SEGUNDO, 1), item(ENTRADA, 3));
        advance(id, "DELIVERED");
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

    // ── Mesas ────────────────────────────────────────────────────────

    private static String table(String number, int capacity, int floor) {
        return "{\"number\":\"" + number + "\",\"capacity\":" + capacity + ",\"floor\":" + floor + "}";
    }

    private List<String> tableNumbers() throws Exception {
        Response tables = call("GET", "/tables?limit=50", null, mesero);
        assertEquals(200, tables.status(), tables.text());
        List<String> numbers = new java.util.ArrayList<>();
        tables.body().get("content").forEach(node -> numbers.add(node.get("number").asString()));
        return numbers;
    }

    @Test
    void onlyManagersCanChangeTables() throws Exception {
        for (String token : List.of(mesero, cajero, cocinero)) {
            assertEquals(403, call("POST", "/tables", table("11", 4, 1), token).status());
            assertEquals(403, call("PUT", "/tables/1", table("1", 6, 1), token).status());
            assertEquals(403, call("DELETE", "/tables/1", null, token).status());
        }
        assertEquals(201, call("POST", "/tables", table("11", 4, 1), staff("GERENTE")).status());
    }

    @Test
    void tablesAreCreatedEditedAndListedByNumber() throws Exception {
        Response created = call("POST", "/tables", table("11", 6, 2), admin);
        assertEquals(201, created.status(), created.text());
        assertEquals("AVAILABLE", created.body().get("status").asString());
        assertEquals("11", tableNumbers().getLast());
        assertEquals("2", tableNumbers().get(1));

        Response edited = call("PUT", "/tables/" + created.body().get("id").asLong(), table("25", 8, 3), admin);
        assertEquals(200, edited.status(), edited.text());
        assertEquals("25", edited.body().get("number").asString());
        assertEquals(8, edited.body().get("capacity").asInt());
        assertEquals(3, edited.body().get("floor").asInt());

        assertEquals(1, call("GET", "/tables?status=AVAILABLE&limit=1", null, mesero).body().get("content").size());
    }

    @Test
    void tableNumberMustBeValidAndUnique() throws Exception {
        assertEquals(409, call("POST", "/tables", table("1", 4, 1), admin).status());
        assertEquals(409, call("PUT", "/tables/2", table("1", 4, 1), admin).status());
        assertEquals(200, call("PUT", "/tables/2", table("2", 5, 1), admin).status());
        for (String body : List.of(table("0", 4, 1), table("A1", 4, 1), table("", 4, 1), table("11", 0, 1), table("11", 4, 0), "{}")) {
            assertEquals(400, call("POST", "/tables", body, admin).status(), body);
        }
    }

    @Test
    void editingATableKeepsItOccupied() throws Exception {
        createOrder(1, item(SEGUNDO, 1));
        Response edited = call("PUT", "/tables/1",
                "{\"number\":\"1\",\"capacity\":6,\"floor\":1,\"status\":\"AVAILABLE\"}", admin);
        assertEquals(200, edited.status(), edited.text());
        assertEquals("OCCUPIED", edited.body().get("status").asString());
    }

    @Test
    void tableWithOpenOrderCannotBeDeleted() throws Exception {
        String id = createOrder(1, item(SEGUNDO, 1));
        Response rejected = call("DELETE", "/tables/1", null, admin);
        assertEquals(409, rejected.status());
        assertTrue(rejected.text().contains("pedido abierto"), rejected.text());

        // Pagado: la mesa se retira, conserva su historial y su número queda libre
        db.update("UPDATE orders SET order_status = 'PAID' WHERE id = ?", id);
        assertEquals(200, call("DELETE", "/tables/1", null, admin).status());
        assertFalse(tableNumbers().contains("1"));
        assertEquals("1", call("GET", "/orders/" + id, null, cajero).body().get("tableNumber").asString());
        assertEquals(409, call("POST", "/orders/create", order(1, item(SEGUNDO, 1)), mesero).status());
        assertEquals(404, call("DELETE", "/tables/1", null, admin).status());
        assertEquals(201, call("POST", "/tables", table("1", 4, 1), admin).status());
    }

    @Test
    void unusedTableIsRemovedForGood() throws Exception {
        long id = call("POST", "/tables", table("11", 4, 1), admin).body().get("id").asLong();
        assertEquals(200, call("DELETE", "/tables/" + id, null, admin).status());
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM tables WHERE id = ?", Integer.class, id));
    }

    @Test
    void ordersShowAndAreSearchedByTableNumberNotId() throws Exception {
        assertEquals(200, call("PUT", "/tables/3", table("50", 4, 1), admin).status());
        Response created = call("POST", "/orders/create", order(3, item(SEGUNDO, 1)), mesero);
        assertEquals("50", created.body().get("tableNumber").asString());

        assertEquals(1, call("GET", "/orders/by-table-number/50", null, mesero).body().get("totalElements").asInt());
        assertEquals(0, call("GET", "/orders/by-table-number/3", null, mesero).body().get("totalElements").asInt());
    }

    // ── Personal ─────────────────────────────────────────────────────

    private static String person(String username, String role, boolean active, String password) {
        return "{\"name\":\"Ana\",\"lastname\":\"Ríos\",\"phone\":\"+51911222333\",\"username\":\"" + username
                + "\",\"email\":\"ana.rios@test.com\",\"role\":\"" + role + "\",\"active\":" + active
                + ",\"password\":" + (password == null ? "null" : "\"" + password + "\"") + "}";
    }

    private long createAna() throws Exception {
        db.update("DELETE FROM tokens WHERE user_id IN (SELECT id FROM \"user\" WHERE email = 'ana.rios@test.com')");
        db.update("DELETE FROM employees WHERE user_id IN (SELECT id FROM \"user\" WHERE email = 'ana.rios@test.com')");
        db.update("DELETE FROM persons WHERE phone = '+51911222333'");
        db.update("DELETE FROM \"user\" WHERE email = 'ana.rios@test.com'");
        Response created = call("POST", "/staff", person("ana.rios", "MESERO", true, PASSWORD), admin);
        assertEquals(201, created.status(), created.text());
        assertFalse(created.text().contains("password"));
        return created.body().get("id").asLong();
    }

    @Test
    void onlyAdministratorsManageStaff() throws Exception {
        for (String token : List.of(mesero, cajero, cocinero, staff("GERENTE"))) {
            assertEquals(403, call("GET", "/staff", null, token).status());
            assertEquals(403, call("POST", "/staff", person("intruso", "ADMINISTRADOR", true, PASSWORD), token).status());
            assertEquals(403, call("PUT", "/staff/1", person("intruso", "ADMINISTRADOR", true, null), token).status());
        }
        assertEquals(200, call("GET", "/staff", null, admin).status());
    }

    @Test
    void createsAccountsForEveryRole() throws Exception {
        for (String role : List.of("MESERO", "CAJERO", "COCINERO", "GERENTE", "ADMINISTRADOR")) {
            createAna();
            db.update("DELETE FROM employees WHERE user_id IN (SELECT id FROM \"user\" WHERE email = 'ana.rios@test.com')");
            db.update("DELETE FROM persons WHERE phone = '+51911222333'");
            db.update("DELETE FROM \"user\" WHERE email = 'ana.rios@test.com'");
            Response created = call("POST", "/staff", person("ana.rios", role, true, PASSWORD), admin);
            assertEquals(201, created.status(), created.text());
            assertEquals(role, created.body().get("role").asString());
            assertEquals(role, login("ana.rios").at("/user/role").asString());
        }
    }

    @Test
    void changingStaffAccessClosesTheirSessions() throws Exception {
        long id = createAna();
        String token = login("ana.rios").at("/tokens/accessToken").asString();
        assertEquals(403, call("GET", "/payments", null, token).status());

        // Sin cambios de acceso, su sesión sigue
        assertEquals(200, call("PUT", "/staff/" + id, person("ana.rios", "MESERO", true, null), admin).status());
        assertEquals(200, call("GET", "/tables", null, token).status());

        Response promoted = call("PUT", "/staff/" + id, person("ana.rios", "CAJERO", true, ""), admin);
        assertEquals("CAJERO", promoted.body().get("role").asString(), promoted.text());
        assertEquals(401, call("GET", "/tables", null, token).status());
        token = login("ana.rios").at("/tokens/accessToken").asString();
        assertEquals(200, call("GET", "/payments", null, token).status());

        assertEquals(200, call("PUT", "/staff/" + id, person("ana.rios", "CAJERO", false, null), admin).status());
        assertEquals(401, call("GET", "/payments", null, token).status());
        assertEquals(400, call("POST", "/auth/login", credentials("ana.rios"), null).status());
    }

    @Test
    void staffDataIsValidatedAndUnique() throws Exception {
        createAna();
        assertEquals(409, call("POST", "/staff", person("ana.rios2", "MESERO", true, PASSWORD), admin).status());
        assertEquals(400, call("POST", "/staff", person("ana", "MESERO", true, PASSWORD), admin).status());
        String other = person("otra.ana", "MESERO", true, "%").replace("+51911222333", "+51911222334").replace("ana.rios@", "otra@");
        for (String weak : List.of("corta1!", "sinmayuscula1!", "Sin espacios 1!")) {
            assertEquals(400, call("POST", "/staff", other.replace("\"%\"", "\"" + weak + "\""), admin).status(), weak);
        }
        assertEquals(400, call("POST", "/staff", other.replace("\"%\"", "null"), admin).status());
    }

    @Test
    void administratorCannotLoseTheirOwnAccess() throws Exception {
        JsonNode me = null;
        for (JsonNode person : call("GET", "/staff", null, admin).body()) {
            if (person.get("username").asString().equals("admin")) me = person;
        }
        assertNotNull(me);
        String body = "{\"name\":\"Admin\",\"lastname\":\"Test\",\"phone\":\"" + me.get("phone").asString() + "\",\"username\":\"admin\",\"email\":\""
                + me.get("email").asString() + "\",\"role\":\"ADMINISTRADOR\",\"active\":true}";
        String path = "/staff/" + me.get("id").asLong();
        assertEquals(200, call("PUT", path, body, admin).status());
        assertEquals(409, call("PUT", path, body.replace("ADMINISTRADOR", "MESERO"), admin).status());
        assertEquals(409, call("PUT", path, body.replace("\"active\":true", "\"active\":false"), admin).status());
        assertEquals(200, call("GET", "/staff", null, admin).status());
    }

    // ── Intentos de login ────────────────────────────────────────────

    @Test
    void repeatedWrongPasswordsAreBlocked() throws Exception {
        String wrong = "{\"username\":\"nadie.existe\",\"password\":\"Equivocada1!\"}";
        for (int i = 0; i < 5; i++) assertEquals(400, call("POST", "/auth/login", wrong, null).status());
        Response blocked = call("POST", "/auth/login", wrong, null);
        assertEquals(429, blocked.status());
        assertTrue(blocked.text().contains("Demasiados intentos"), blocked.text());
        login("test_cajero");
    }

    // ── Stock mínimo ─────────────────────────────────────────────────

    @Test
    void lowStockIsListedAndAnnouncedOnce() throws Exception {
        long drink = db.queryForObject("SELECT inventory_id FROM product_inventory WHERE product_id = ?", Long.class, BEBIDA);
        assertEquals(0, call("GET", "/inventory/low-stock", null, cocinero).body().size());
        assertEquals(403, call("GET", "/inventory/low-stock", null, mesero).status());
        assertEquals(400, call("PUT", "/inventory/" + drink, "{\"minStock\":-1}", admin).status());
        assertEquals(200, call("PUT", "/inventory/" + drink, "{\"quantity\":10,\"minStock\":8}", admin).status());

        BlockingQueue<String> events = new ArrayBlockingQueue<>(10);
        StompSession listener = connect(cocinero);
        subscribe(listener, "/topic/inventory", events);
        createOrder(1, item(BEBIDA, 1));
        assertNull(events.poll(1, TimeUnit.SECONDS));
        createOrder(2, item(BEBIDA, 1));
        String event = events.poll(5, TimeUnit.SECONDS);
        assertNotNull(event);
        assertTrue(event.contains("STOCK_LOW"), event);
        createOrder(3, item(BEBIDA, 1));
        assertNull(events.poll(1, TimeUnit.SECONDS));
        createOrder(4, item(BEBIDA, 7));
        event = events.poll(5, TimeUnit.SECONDS);
        assertNotNull(event);
        assertTrue(event.contains("\"quantity\":0"), event);
        listener.disconnect();

        JsonNode low = call("GET", "/inventory/low-stock", null, cocinero).body();
        assertEquals(1, low.size());
        assertEquals(0, low.get(0).get("quantity").asInt());
        assertEquals(8, call("GET", "/products/" + BEBIDA, null, mesero).body().get("minStock").asInt());
    }

    // ── Auditoría de lógica ──────────────────────────────────────────

    @Test
    void cashNeedsAnOpenShiftAndCountedCashCannotBeDeleted() throws Exception {
        String counted = deliveredOrder();
        assertEquals(201, payCash(counted).status());
        long payment = paymentOf(counted);
        db.update("UPDATE cash_shift SET notes = 'Sencillo en la caja'");
        assertEquals("Sencillo en la caja\nCierre: Todo bien",
                closeShift("{\"finalAmount\":110,\"notes\":\"Todo bien\"}").body().get("notes").asString());

        String id = deliveredOrder();
        Response cash = payCash(id);
        assertEquals(409, cash.status());
        assertTrue(cash.text().contains("turno"), cash.text());
        assertEquals("DELIVERED", orderStatus(id));
        assertEquals(201, pay(id, "YAPE", cajero).status(), "Yape no necesita turno");

        assertEquals(409, call("DELETE", "/payments/" + payment, null, admin).status());
        assertTrue(call("DELETE", "/payments/" + paymentOf(id), null, admin).status() < 300);
    }

    @Test
    void aSeparacionIsChargedOnceDelivered() throws Exception {
        double initial = stock();
        long customer = namedCustomer("Rosa", "Quispe", "45671299");
        JsonNode created = separar("\"customerId\":" + customer, item(ENTRADA, 2), item(SEGUNDO, 1), item(BEBIDA, 1)).body();
        long id = created.get("id").asLong();
        assertEquals(18.0, created.get("totalPrice").asDouble(), "una entrada gratis");
        assertTrue(stock() < initial, "se reservan los insumos");
        double reserved = stock();

        List<Callable<Integer>> twice = List.of(() -> separacion(id, "ENTREGADA").status(), () -> separacion(id, "ENTREGADA").status());
        try (var pool = Executors.newFixedThreadPool(2)) {
            List<Integer> results = new ArrayList<>();
            for (var result : pool.invokeAll(twice)) results.add(result.get());
            results.sort(null);
            assertEquals(List.of(200, 409), results);
        }
        assertEquals(reserved, stock(), 0.001, "no se descuenta otra vez");

        JsonNode delivered = call("GET", "/separaciones/" + id, null, mesero).body();
        String order = delivered.get("orderId").asString();
        assertEquals("DELIVERED", delivered.get("orderStatus").asString());
        JsonNode body = call("GET", "/orders/" + order, null, cajero).body();
        assertTrue(body.get("tableId").isNull());
        assertEquals("Rosa Quispe", body.get("customerName").asString());
        assertEquals(18.0, body.get("totalPrice").asDouble());
        assertEquals(409, update(order, item(SEGUNDO, 2)).status());

        assertEquals(201, payCash(order).status());
        assertEquals("PAID", call("GET", "/separaciones/" + id, null, mesero).body().get("orderStatus").asString());
        assertEquals(customer, db.queryForObject("SELECT customer_id FROM payments WHERE order_id = ?", Long.class, order));
        assertEquals(1, call("GET", "/payments?q=quispe", null, cajero).body().get("content").size());
        assertEquals(1, call("GET", "/orders?status=PAID", null, cajero).body().get("content").size());
        assertEquals(18.0, closeShift("{\"finalAmount\":118}").body().get("expectedAmount").asDouble() - 100);
    }

    @Test
    void cancellingASeparacionReturnsStockOnlyIfItWasNotCooked() throws Exception {
        double initial = stock();
        long pending = separar("\"clientName\":\"Luis\"", item(SEGUNDO, 2)).body().get("id").asLong();
        assertEquals(200, separacion(pending, "CANCELADA").status());
        assertEquals(initial, stock(), 0.001);

        long ready = separar("\"clientName\":\"Luis\"", item(SEGUNDO, 1)).body().get("id").asLong();
        double cooked = stock();
        assertEquals(200, separacion(ready, "LISTA").status());
        assertEquals(200, separacion(ready, "CANCELADA").status());
        assertEquals(cooked, stock(), 0.001);
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM orders", Integer.class));
    }

    @Test
    void separacionesFromOtherDaysStayVisibleUntilTheyAreFinished() throws Exception {
        long forgotten = separar("\"clientName\":\"Luis\"", item(BEBIDA, 1)).body().get("id").asLong();
        long finished = separar("\"clientName\":\"Eva\"", item(BEBIDA, 1)).body().get("id").asLong();
        separacion(finished, "ENTREGADA");
        db.update("UPDATE separacion SET date = date - 1");
        JsonNode today = call("GET", "/separaciones/hoy", null, mesero).body();
        assertEquals(1, today.size());
        assertEquals(forgotten, today.get(0).get("id").asLong());
    }

    @Test
    void eachMenuUsesOneCredit() throws Exception {
        long customer = namedCustomer("Pedro", "Rojas", "45671288");
        String plan = "{\"customerId\":" + customer + ",\"planCredits\":3,\"planPricePerMeal\":%s}";
        long id = call("POST", "/pensionistas", plan.formatted("8"), admin).body().get("id").asLong();

        // Dos menús y una bebida: dos créditos
        Response two = separar("\"pensionistaId\":" + id, item(ENTRADA, 2), item(SEGUNDO, 2), item(BEBIDA, 1));
        assertEquals(2, two.body().get("credits").asInt());
        assertEquals(16.0, two.body().get("totalPrice").asDouble());
        assertEquals(2, call("GET", "/pensionistas/" + id, null, admin).body().get("creditsReserved").asInt());

        Response over = separar("\"pensionistaId\":" + id, item(SEGUNDO, 2));
        assertEquals(409, over.status());
        assertTrue(over.text().contains("le quedan 1"), over.text());

        long first = two.body().get("id").asLong();
        assertEquals(200, separacion(first, "ENTREGADA").status());
        assertEquals(409, separacion(first, "ENTREGADA").status());
        JsonNode after = call("GET", "/pensionistas/" + id, null, admin).body();
        assertEquals(1, after.get("creditsRemaining").asInt());
        assertEquals(0, after.get("creditsReserved").asInt());
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM orders", Integer.class), "ya pagó su plan");

        // Editar cambia el precio, no los créditos
        JsonNode edited = call("PUT", "/pensionistas/" + id, plan.formatted("9"), admin).body();
        assertEquals(9.0, edited.get("planPricePerMeal").asDouble());
        assertEquals(1, edited.get("creditsRemaining").asInt());

        long last = separar("\"pensionistaId\":" + id, item(BEBIDA, 1)).body().get("id").asLong();
        assertEquals(200, separacion(last, "ENTREGADA").status());
        assertFalse(call("GET", "/pensionistas/" + id, null, admin).body().get("active").asBoolean());
    }

    @Test
    void portionsCountOrdersAndLimitSeparaciones() throws Exception {
        String portions = "[{\"productId\":6,\"estimatedPortions\":%d}]";
        assertEquals(200, call("POST", "/menu-diario/bulk", portions.formatted(3), admin).status());
        String order = createOrder(1, item(SEGUNDO, 1));
        assertTrue(separar("\"clientName\":\"Ana\"", item(SEGUNDO, 1)).status() < 300);
        JsonNode menu = call("GET", "/menu-diario/hoy", null, mesero).body().get(0);
        assertEquals(2, menu.get("usedPortions").asInt());
        assertEquals(1, menu.get("remainingPortions").asInt());

        Response over = separar("\"clientName\":\"Ana\"", item(SEGUNDO, 1), item(SEGUNDO, 1));
        assertEquals(400, over.status());
        assertTrue(over.text().contains("Solo quedan 1"), over.text());

        cancel(order, cajero);
        assertEquals(1, call("GET", "/menu-diario/hoy", null, mesero).body().get(0).get("usedPortions").asInt());
        assertEquals(200, call("POST", "/menu-diario/bulk", portions.formatted(0), admin).status());
        assertEquals(0, call("GET", "/menu-diario/hoy", null, mesero).body().size());
        assertTrue(separar("\"clientName\":\"Ana\"", item(SEGUNDO, 9)).status() < 300, "sin límite");
    }

    @Test
    void portionsAlsoLimitTableOrders() throws Exception {
        String portions = "[{\"productId\":6,\"estimatedPortions\":%d}]";
        call("POST", "/menu-diario/bulk", portions.formatted(3), admin);
        Response over = call("POST", "/orders/create", order(1, item(SEGUNDO, 2), item(SEGUNDO, 2)), mesero);
        assertEquals(400, over.status());
        assertTrue(over.text().contains("Solo quedan 3"), over.text());

        String id = createOrder(1, item(SEGUNDO, 2), item(ENTRADA, 30));
        assertEquals(400, update(id, item(SEGUNDO, 4), item(ENTRADA, 30)).status());
        assertEquals(200, update(id, item(SEGUNDO, 3), item(ENTRADA, 40)).status(), "solo cuenta lo que se agrega");
        assertTrue(call("POST", "/orders/create", order(2, item(SEGUNDO, 1)), mesero).text().contains("Ya no quedan porciones"));

        // Bajar el límite no impide corregir un pedido que ya lo pasó
        call("POST", "/menu-diario/bulk", portions.formatted(1), admin);
        assertEquals(200, update(id, item(SEGUNDO, 3), item(BEBIDA, 1)).status());
        assertEquals(200, update(id, item(SEGUNDO, 2)).status());

        // Dos mesas a la vez no toman la misma porción
        call("POST", "/menu-diario/bulk", portions.formatted(4), admin);
        List<Callable<Integer>> calls = IntStream.rangeClosed(2, 7).<Callable<Integer>>mapToObj(table ->
                () -> call("POST", "/orders/create", order(table, item(SEGUNDO, 1)), mesero).status()).toList();
        int created = 0;
        try (var pool = Executors.newFixedThreadPool(6)) {
            for (var result : pool.invokeAll(calls)) if (result.get() < 300) created++;
        }
        assertEquals(2, created);

        call("POST", "/menu-diario/bulk", portions.formatted(0), admin);
        createOrder(8, item(SEGUNDO, 9));
    }

    private List<Long> soldOut() throws Exception {
        List<Long> ids = new ArrayList<>();
        call("GET", "/products/sold-out", null, mesero).body().forEach(id -> ids.add(id.asLong()));
        return ids;
    }

    @Test
    void soldOutProductsAreTheOnesAnOrderWouldReject() throws Exception {
        assertEquals(List.of(), soldOut());

        // Bebida: justo una unidad alcanza; al venderla se agota y al cancelar vuelve
        long drink = db.queryForObject("SELECT inventory_id FROM product_inventory WHERE product_id = ?", Long.class, BEBIDA);
        db.update("UPDATE inventory SET quantity = 1 WHERE id = ?", drink);
        assertEquals(List.of(), soldOut());
        String last = createOrder(1, item(BEBIDA, 1));
        assertEquals(List.of((long) BEBIDA), soldOut());
        assertEquals(200, cancel(last, cajero).status());
        assertEquals(List.of(), soldOut());

        // Plato: con un insumo por debajo de lo que pide la receta, aunque no esté en cero
        long ingredient = db.queryForObject("SELECT MIN(inventory_id) FROM product_inventory WHERE product_id = ?", Long.class, SEGUNDO);
        db.update("UPDATE inventory SET quantity = 0.000001 WHERE id = ?", ingredient);
        List<Long> listed = soldOut();
        assertTrue(listed.contains((long) SEGUNDO));
        for (long id : db.queryForList("SELECT id FROM product WHERE active AND available ORDER BY id", Long.class)) {
            Response order = call("POST", "/orders/create", order(2, item((int) id, 1)), mesero);
            assertEquals(listed.contains(id), order.status() == 400, id + ": " + order.text());
            if (order.status() < 300) cancel(order.body().get("id").asString(), cajero);
        }

        // Sin receta no depende de insumos, pero sí de las porciones del día
        try {
            db.update("UPDATE product SET without_recipe = true WHERE id = ?", SEGUNDO);
            assertFalse(soldOut().contains((long) SEGUNDO));
            String portions = "[{\"productId\":6,\"estimatedPortions\":%d}]";
            call("POST", "/menu-diario/bulk", portions.formatted(1), admin);
            createOrder(3, item(SEGUNDO, 1));
            assertTrue(soldOut().contains((long) SEGUNDO));

            BlockingQueue<String> events = new ArrayBlockingQueue<>(10);
            StompSession listener = connect(mesero);
            subscribe(listener, "/topic/products", events);
            call("POST", "/menu-diario/bulk", portions.formatted(2), admin);
            String event = events.poll(5, TimeUnit.SECONDS);
            assertNotNull(event);
            assertTrue(event.contains("SOLD_OUT_CHANGED"), event);
            assertFalse(soldOut().contains((long) SEGUNDO));
            assertEquals(200, call("PUT", "/inventory/" + ingredient, "{\"quantity\":100}", admin).status());
            assertNotNull(events.poll(5, TimeUnit.SECONDS), "reponer un insumo también avisa");
            listener.disconnect();
        } finally {
            db.update("UPDATE product SET without_recipe = false WHERE id = ?", SEGUNDO);
        }
    }

    @Test
    void cancellingReturnsWhatWasUsedEvenIfTheRecipeChanged() throws Exception {
        List<java.util.Map<String, Object>> recipe = db.queryForList("SELECT id, quantity FROM product_inventory WHERE product_id = ?", SEGUNDO);
        try {
            double initial = stock();
            String id = createOrder(1, item(SEGUNDO, 3));
            db.update("UPDATE product_inventory SET quantity = quantity * 5 WHERE product_id = ?", SEGUNDO);
            assertEquals(200, update(id, item(SEGUNDO, 1)).status());
            assertEquals(200, cancel(id, cajero).status());
            assertEquals(initial, stock(), 0.001);

            // Un pedido anterior al registro devuelve según la receta actual
            String old = createOrder(1, item(SEGUNDO, 2));
            db.update("DELETE FROM product_order_stock");
            assertEquals(200, cancel(old, cajero).status());
            assertEquals(initial, stock(), 0.001);
        } finally {
            recipe.forEach(row -> db.update("UPDATE product_inventory SET quantity = ? WHERE id = ?", row.get("quantity"), row.get("id")));
        }
    }

    @Test
    void anOrderChangedByAnotherPersonIsNotOverwritten() throws Exception {
        String id = createOrder(1, item(SEGUNDO, 1));
        int revision = call("GET", "/orders/" + id, null, mesero).body().get("revision").asInt();
        String body = "{\"tableId\":1,\"comment\":\"\",\"revision\":%d,\"orderEmployees\":[],\"productOrders\":[%s]}";
        Response first = call("PUT", "/orders/" + id, body.formatted(revision, item(SEGUNDO, 2)), mesero);
        assertEquals(revision + 1, first.body().get("revision").asInt());
        assertEquals(409, call("PUT", "/orders/" + id, body.formatted(revision, item(SEGUNDO, 5)), mesero).status());
        // Que la cocina avance no es una edición
        status(id, "PREPARING", cocinero);
        assertEquals(200, call("PUT", "/orders/" + id, body.formatted(revision + 1, item(SEGUNDO, 3)), mesero).status());
        assertEquals(200, update(id, item(SEGUNDO, 4)).status(), "la versión anterior de la pantalla no envía revisión");
    }

    @Test
    void withdrawnProductsStayInOpenOrdersButCannotBeAdded() throws Exception {
        try {
            String id = createOrder(1, item(SEGUNDO, 1), item(BEBIDA, 2));
            assertTrue(call("DELETE", "/products/" + BEBIDA, null, admin).status() < 300);
            assertEquals(200, update(id, item(SEGUNDO, 2), item(BEBIDA, 1)).status());
            assertEquals(400, update(id, item(SEGUNDO, 2), item(BEBIDA, 2)).status());
            assertEquals(400, call("POST", "/orders/create", order(2, item(BEBIDA, 1)), mesero).status());
            assertEquals(1, call("POST", "/products/find-by-ids", "[" + BEBIDA + "]", mesero).body().size());
            String all = call("GET", "/products?limit=500&page=1", null, mesero).text();
            assertFalse(all.contains("\"id\":" + BEBIDA + ","), "los eliminados no se listan");
        } finally {
            db.update("UPDATE product SET active = true, available = true WHERE id = ?", BEBIDA);
        }
    }

    @Test
    void changingAProductTypeDoesNotChangePastSales() throws Exception {
        String id = createOrder(1, item(ENTRADA, 1), item(SEGUNDO, 1));
        Long type = db.queryForObject("SELECT product_type_id FROM product WHERE id = ?", Long.class, ENTRADA);
        try {
            db.update("UPDATE product SET product_type_id = (SELECT product_type_id FROM product WHERE id = ?) WHERE id = ?", BEBIDA, ENTRADA);
            assertEquals(20.0, update(id, item(ENTRADA, 1), item(SEGUNDO, 2)).body().get("totalPrice").asDouble());
        } finally {
            db.update("UPDATE product SET product_type_id = ? WHERE id = ?", type, ENTRADA);
        }
    }

    @Test
    void aDeletedProductIsRecoveredByItsName() throws Exception {
        long type = db.queryForObject("SELECT product_type_id FROM product WHERE id = ?", Long.class, BEBIDA);
        String name = "Chicha " + UUID.randomUUID();
        String body = "{\"name\":\"%s\",\"description\":\"d\",\"price\":%d,\"productTypeId\":" + type + ",\"initialQuantity\":%d,\"minStock\":2}";
        Response created = call("POST", "/products", body.formatted(name, 4, 0), admin);
        assertTrue(created.status() < 300, created.text());
        long id = created.body().get("id").asLong();
        assertEquals(409, call("POST", "/products", body.formatted(name.toUpperCase(), 4, 0), admin).status());

        assertTrue(call("DELETE", "/products/" + id, null, admin).status() < 300);
        Response again = call("POST", "/products", body.formatted(name, 6, 7), admin);
        assertTrue(again.status() < 300, again.text());
        assertEquals(id, again.body().get("id").asLong());
        assertEquals(6.0, again.body().get("price").asDouble());
        assertEquals(7.0, db.queryForObject("SELECT i.quantity FROM inventory i JOIN product_inventory pi ON pi.inventory_id = i.id WHERE pi.product_id = ?", Double.class, id));
    }

    @Test
    void renamingADrinkRenamesItsStockAndFreesTheOldName() throws Exception {
        long drinks = db.queryForObject("SELECT product_type_id FROM product WHERE id = ?", Long.class, BEBIDA);
        long dishes = db.queryForObject("SELECT product_type_id FROM product WHERE id = ?", Long.class, SEGUNDO);
        String name = "Maracuyá " + UUID.randomUUID(), renamed = "Jugo " + UUID.randomUUID();
        String body = "{\"name\":\"%s\",\"description\":\"\",\"price\":4,\"productTypeId\":%d,\"initialQuantity\":5}";
        long id = call("POST", "/products", body.formatted(name, drinks), admin).body().get("id").asLong();
        long stock = db.queryForObject("SELECT inventory_id FROM product WHERE id = ?", Long.class, id);

        Response updated = call("PUT", "/products/" + id, body.formatted("  " + renamed + " ", drinks), admin);
        assertEquals(200, updated.status(), updated.text());
        assertEquals(renamed, updated.body().get("name").asString());
        assertEquals(renamed, db.queryForObject("SELECT name FROM inventory WHERE id = ?", String.class, stock));
        assertEquals(5.0, quantity(stock));

        Response reused = call("POST", "/products", body.formatted(name, drinks), admin);
        assertEquals(200, reused.status(), reused.text());

        String ingredient = db.queryForObject("SELECT name FROM inventory WHERE type = 'INGREDIENT' LIMIT 1", String.class);
        assertEquals(409, call("PUT", "/products/" + id, body.formatted(ingredient, drinks), admin).status());
        assertEquals(renamed, db.queryForObject("SELECT name FROM product WHERE id = ?", String.class, id));

        // Al pasar a plato con otro nombre, su stock no queda suelto
        assertEquals(200, call("PUT", "/products/" + id, body.formatted(renamed + " 2", dishes), admin).status());
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM inventory WHERE id = ?", Integer.class, stock));
    }

    @Test
    void aDishMarkedWithoutRecipeSellsFreelyAndKeepsItsRecipe() throws Exception {
        long dishes = db.queryForObject("SELECT product_type_id FROM product WHERE id = ?", Long.class, SEGUNDO);
        long drinks = db.queryForObject("SELECT product_type_id FROM product WHERE id = ?", Long.class, BEBIDA);
        var ingredient = db.queryForMap("SELECT id, unit_of_measure FROM inventory WHERE type = 'INGREDIENT' ORDER BY id LIMIT 1");
        long stock = ((Number) ingredient.get("id")).longValue();
        db.update("UPDATE inventory SET quantity = 1 WHERE id = ?", stock);
        String recipe = ",\"recipe\":[{\"inventoryId\":" + stock + ",\"quantity\":1,\"unitOfMeasure\":\"" + ingredient.get("unit_of_measure") + "\"}]";
        String body = "{\"name\":\"Plato " + UUID.randomUUID() + "\",\"description\":\"\",\"price\":9,\"productTypeId\":%d%s}";

        Response created = call("POST", "/products", body.formatted(dishes, recipe), admin);
        assertFalse(created.body().get("withoutRecipe").asBoolean());
        int id = created.body().get("id").asInt();
        String path = "/products/" + id;
        assertEquals(400, call("POST", "/orders/create", order(1, item(id, 2)), mesero).status());

        Response marked = call("PUT", path, body.formatted(dishes, recipe + ",\"withoutRecipe\":true"), admin);
        assertTrue(marked.body().get("withoutRecipe").asBoolean(), marked.text());
        String order = createOrder(1, item(id, 5));
        assertEquals(1.0, quantity(stock));
        assertEquals(200, cancel(order, cajero).status());
        assertEquals(1.0, quantity(stock));
        assertEquals(1, call("GET", "/product-inventory/recipe/" + id, null, admin).body().size());

        // Sin el dato (pantalla anterior) queda como estaba; al desmarcarlo vuelve a controlar los insumos
        assertTrue(call("PUT", path, body.formatted(dishes, ""), admin).body().get("withoutRecipe").asBoolean());
        assertEquals(200, call("PUT", path, body.formatted(dishes, ",\"withoutRecipe\":false"), admin).status());
        assertEquals(400, call("POST", "/orders/create", order(1, item(id, 2)), mesero).status());
        createOrder(1, item(id, 1));
        assertEquals(0.0, quantity(stock));

        // Una bebida siempre controla su stock
        Response drink = call("PUT", path, body.formatted(drinks, ",\"withoutRecipe\":true,\"initialQuantity\":1"), admin);
        assertFalse(drink.body().get("withoutRecipe").asBoolean(), drink.text());
    }

    @Test
    void theKitchenUploadsProductPhotosAndTheSyncKeepsThem() throws Exception {
        byte[] jpeg = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 1, 2, 3};
        try {
            Response uploaded = uploadPhoto(SEGUNDO, jpeg, cocinero);
            assertEquals(200, uploaded.status(), uploaded.text());
            var sent = ArgumentCaptor.forClass(PutObjectRequest.class);
            verify(s3Client).putObject(sent.capture(), any(RequestBody.class));
            String key = sent.getValue().key();
            assertTrue(key.startsWith("products/uploads/" + SEGUNDO + "-") && key.endsWith(".jpeg"), key);
            assertEquals("image/jpeg", sent.getValue().contentType());
            assertTrue(uploaded.body().get("imageUrl").asString().contains(key), uploaded.text());

            when(s3Client.listObjectsV2(any(ListObjectsV2Request.class))).thenReturn(ListObjectsV2Response.builder()
                    .contents(S3Object.builder().key("products/lomito-saltado.webp").build()).isTruncated(false).build());
            assertEquals(200, call("POST", "/products/sync-images", null, admin).status());
            assertTrue(call("GET", "/products/" + SEGUNDO, null, mesero).body().get("imageUrl").asString().contains(key));

            assertEquals(403, uploadPhoto(SEGUNDO, jpeg, mesero).status());
            assertEquals(400, uploadPhoto(SEGUNDO, "<svg/>".getBytes(), admin).status());
            assertEquals(404, uploadPhoto(999999, jpeg, admin).status());
            verify(s3Client, times(1)).putObject(any(PutObjectRequest.class), any(RequestBody.class));

            when(s3Client.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
                    .thenThrow(SdkClientException.create("sin red"));
            assertTrue(uploadPhoto(SEGUNDO, jpeg, admin).text().contains("No se pudo guardar la foto"));
            assertTrue(call("GET", "/products/" + SEGUNDO, null, mesero).body().get("imageUrl").asString().contains(key));
        } finally {
            db.update("UPDATE product SET image_url = NULL WHERE id = ?", SEGUNDO);
        }
    }

    private Response uploadPhoto(int productId, byte[] content, String token) throws Exception {
        var body = new ByteArrayOutputStream();
        body.writeBytes("--limite\r\nContent-Disposition: form-data; name=\"file\"; filename=\"foto.jpg\"\r\n\r\n".getBytes());
        body.writeBytes(content);
        body.writeBytes("\r\n--limite--\r\n".getBytes());
        var response = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/products/" + productId + "/image"))
                .header("Content-Type", "multipart/form-data; boundary=limite").header("Authorization", "Bearer " + token)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray())).build(), HttpResponse.BodyHandlers.ofString());
        return new Response(response.statusCode(), response.body(), json.readTree(response.body()));
    }

    @Test
    void editingStockKeepsTheSalesMadeMeanwhile() throws Exception {
        long drink = db.queryForObject("SELECT inventory_id FROM product_inventory WHERE product_id = ?", Long.class, BEBIDA);
        db.update("UPDATE inventory SET quantity = 10 WHERE id = ?", drink);
        createOrder(1, item(BEBIDA, 3));
        // Se veían 10 y se cargaron 5 más, mientras se vendían 3
        call("PUT", "/inventory/" + drink, "{\"quantity\":15,\"previousQuantity\":10}", admin);
        assertEquals(12.0, quantity(drink));
        assertEquals(200, call("PUT", "/inventory/" + drink, "{\"minStock\":1}", admin).status());
        assertEquals(12.0, quantity(drink));
        assertEquals(200, call("PUT", "/inventory/" + drink, "{\"quantity\":0}", admin).status());
        assertEquals(0.0, quantity(drink));
    }

    @Test
    void changingTheUnitConvertsTheStock() throws Exception {
        Response created = call("POST", "/inventory", "{\"name\":\"Insumo " + UUID.randomUUID()
                + "\",\"quantity\":2,\"unitOfMeasure\":\"KG\",\"type\":\"INGREDIENT\",\"minStock\":1}", admin);
        assertTrue(created.status() < 300, created.text());
        long id = created.body().get("id").asLong();
        assertEquals(200, call("PUT", "/inventory/" + id, "{\"unitOfMeasure\":\"G\"}", admin).status());
        assertEquals(2000.0, quantity(id));
        assertEquals(1000.0, db.queryForObject("SELECT min_stock FROM inventory WHERE id = ?", Double.class, id));
        // Unidad y cantidad a la vez: lo escrito ya está en la unidad nueva
        assertEquals(200, call("PUT", "/inventory/" + id,
                "{\"unitOfMeasure\":\"KG\",\"quantity\":1.5,\"previousQuantity\":2000,\"minStock\":0.5}", admin).status());
        assertEquals(1.5, quantity(id));
        double minStock = db.queryForObject("SELECT min_stock FROM inventory WHERE id = ?", Double.class, id);
        assertEquals(0.5, minStock);
        assertEquals(400, call("PUT", "/inventory/" + id, "{\"unitOfMeasure\":\"L\"}", admin).status());

        Long used = db.queryForObject("SELECT MIN(inventory_id) FROM product_inventory WHERE product_id = ?", Long.class, SEGUNDO);
        assertEquals(409, call("PUT", "/inventory/" + used, "{\"quantity\":5,\"unitOfMeasure\":\"UNIDAD\"}", admin).status());
        db.update("DELETE FROM inventory WHERE id = ?", id);
    }

    @Test
    void customersMayNotHavePhoneAndDuplicatesAreExplained() throws Exception {
        List<Long> ids = new ArrayList<>();
        for (String phone : List.of("\"phone\":\"\",", "\"phone\":\"+51999000000\",", "")) {
            Response created = call("POST", "/customers", "{\"name\":\"Sin teléfono\"," + phone + "\"email\":\"\"}", cajero);
            assertTrue(created.status() < 300, created.text());
            ids.add(created.body().get("id").asLong());
        }
        long owner = namedCustomer("Dueña", null, "45671277");
        db.update("UPDATE persons SET phone = '+51987000111' WHERE id = ?", owner);
        Response repeated = call("PUT", "/customers/" + ids.getFirst(), "{\"name\":\"Otro\",\"phone\":\"+51987000111\"}", admin);
        assertEquals(409, repeated.status());
        assertTrue(repeated.text().contains("Dueña"), repeated.text());
        Response document = call("POST", "/customers", "{\"name\":\"Otro\",\"documentNumber\":\"45671277\"}", cajero);
        assertEquals(409, document.status(), document.text());
        assertEquals(200, call("PUT", "/customers/" + owner, "{\"name\":\"Dueña\",\"phone\":\"+51987000111\",\"documentNumber\":\"45671277\"}", admin).status());
    }

    @Test
    void aCustomerOnlyNeedsANameButItsDniMustBeConsultedToCharge() throws Exception {
        db.update("DELETE FROM customers WHERE document_number IN ('70000001', '70000002')");
        DniResponseDto found = new DniResponseDto();
        found.setSuccess(true);
        found.setData(new DniResponseDto.DataDni());
        when(factilizaClient.consultaDni("70000001")).thenReturn(found);

        // Solo con el nombre se cobra y se emite, sin gastar consultas
        Response named = call("POST", "/customers", "{\"name\":\"Rosa\"}", cajero);
        assertTrue(named.status() < 300, named.text());
        long rosa = named.body().get("id").asLong();
        long payment = pay(deliveredOrder(), rosa).body().get("id").asLong();
        nubefactReplies(200, ACCEPTED);
        assertEquals(201, issue(payment, "RECEIPT", null).status());
        assertEquals("-", sentToNubefact().get("cliente_numero_de_documento").asString());
        verify(factilizaClient, never()).consultaDni(anyString());

        // Escrito a mano se guarda, pero no sirve para cobrar
        String withDni = "{\"name\":\"Rosa\",\"documentNumber\":\"70000001\"}";
        assertFalse(call("PUT", "/customers/" + rosa, withDni, cajero).body().get("documentVerified").asBoolean());
        String order = deliveredOrder();
        Response rejected = pay(order, rosa);
        assertEquals(400, rejected.status());
        assertTrue(rejected.text().contains("70000001"), rejected.text());

        // Se consulta una sola vez aunque se pida de nuevo
        for (int i = 0; i < 2; i++) assertEquals(200, call("GET", "/factiliza/consultar/dni/70000001", null, cajero).status());
        verify(factilizaClient, times(1)).consultaDni("70000001");
        assertTrue(call("PUT", "/customers/" + rosa, withDni, cajero).body().get("documentVerified").asBoolean());
        assertEquals(201, pay(order, rosa).status());

        // Otro documento vuelve a quedar sin consultar, y vacío lo quita
        assertFalse(call("PUT", "/customers/" + rosa, withDni.replace("70000001", "70000002"), cajero)
                .body().get("documentVerified").asBoolean());
        JsonNode cleared = call("PUT", "/customers/" + rosa, withDni.replace("70000001", ""), cajero).body();
        assertTrue(cleared.get("documentNumber").isNull());
        assertEquals(201, pay(deliveredOrder(), rosa).status());
    }

    @Test
    void theDniOfASeparacionIsOnlyRequiredByItsVoucher() throws Exception {
        long customer = customer("70000003", null);
        db.update("UPDATE customers SET document_verified = FALSE WHERE id = ?", customer);
        long payment = paidOrder(item(SEGUNDO, 1));
        db.update("UPDATE payments SET customer_id = ? WHERE id = ?", customer, payment);

        Response rejected = issue(payment, "RECEIPT", null);
        assertEquals(400, rejected.status());
        assertTrue(rejected.text().contains("70000003"), rejected.text());
        assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM vouchers", Integer.class));
    }

    @Test
    void vouchersWithoutAnswerFromSunatNeedAttention() throws Exception {
        long payment = paidOrder(item(SEGUNDO, 1));
        nubefactReplies(500, "");
        issue(payment, "RECEIPT", null);
        db.update("UPDATE vouchers SET status = 'SENT', issued_at = now() - interval '3 days'");
        assertEquals(List.of(payment), unresolved());
        db.update("UPDATE vouchers SET issued_at = now()");
        assertEquals(List.of(), unresolved());
    }

    // ── Base de datos ────────────────────────────────────────────────

    @Test
    void aCategoryWithProductsCannotBeDeleted() throws Exception {
        paidOrder(item(BEBIDA, 1));
        Long type = db.queryForObject("SELECT product_type_id FROM product WHERE id = ?", Long.class, BEBIDA);
        int products = db.queryForObject("SELECT COUNT(*) FROM product", Integer.class);

        assertEquals(409, call("DELETE", "/products-types/" + type, null, admin).status());
        assertEquals(products, db.queryForObject("SELECT COUNT(*) FROM product", Integer.class));
        assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM product_order", Integer.class));

        Long empty = db.queryForObject("INSERT INTO product_type (name) VALUES ('VACÍA') RETURNING id", Long.class);
        assertEquals(200, call("DELETE", "/products-types/" + empty, null, admin).status());
    }

    @Test
    void listsUseTheSameQueriesForAnyNumberOfRows() throws Exception {
        paidOrder(item(SEGUNDO, 1), item(BEBIDA, 1));
        long orders = queries("/orders"), payments = queries("/payments"), users = queries("/users");
        for (int i = 0; i < 6; i++) paidOrder(item(SEGUNDO, 1), item(ENTRADA, 1), item(BEBIDA, 1));
        assertEquals(orders, queries("/orders"));
        assertEquals(payments, queries("/payments"));
        assertTrue(orders <= 12 && payments <= 15, orders + " y " + payments);
        assertTrue(users <= 6, "usuarios: " + users);
    }

    private long queries(String path) throws Exception {
        var statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.setStatisticsEnabled(true);
        statistics.clear();
        assertEquals(200, call("GET", path + "?limit=50", null, admin).status());
        return statistics.getPrepareStatementCount();
    }

    @Test
    void invalidPagesAreRejected() throws Exception {
        for (String path : List.of("/orders", "/customers", "/payments", "/products", "/vouchers")) {
            assertEquals(200, call("GET", path + "?limit=500", null, admin).status(), path);
            for (String query : List.of("limit=501", "limit=0", "sortField=noExiste", "sortField=user.password")) {
                Response response = call("GET", path + "?" + query, null, admin);
                assertEquals(400, response.status(), path + "?" + query + ": " + response.text());
            }
        }
    }

    @Test
    void aBusyOrderAnswersInsteadOfWaitingForever() throws Exception {
        String id = createOrder(1, item(SEGUNDO, 1));
        try (var other = db.getDataSource().getConnection()) {
            other.setAutoCommit(false);
            other.createStatement().execute("SELECT 1 FROM orders WHERE id = '" + id + "' FOR UPDATE");
            Response blocked = status(id, "PREPARING", cocinero);
            assertEquals(409, blocked.status(), blocked.text());
            other.rollback();
            other.setAutoCommit(true);
        }
        assertEquals(200, status(id, "PREPARING", cocinero).status());
    }

    @Test
    void theDatabaseItselfRejectsImpossibleData() throws Exception {
        createOrder(1, item(SEGUNDO, 1));
        Class<DataIntegrityViolationException> rejected = DataIntegrityViolationException.class;
        assertThrows(rejected, () -> db.update("INSERT INTO orders (id, order_status, table_id, total_price, total_items, paid, created_at)"
                + " SELECT 'otro', 'PENDING', table_id, 1, 1, false, now() FROM orders"));
        assertThrows(rejected, () -> db.update("UPDATE inventory SET quantity = -1"));
        assertThrows(rejected, () -> db.update("UPDATE orders SET order_status = 'OTRO'"));
        assertThrows(rejected, () -> db.update("INSERT INTO product_inventory (product_id, inventory_id, quantity, unit_of_measure)"
                + " SELECT product_id, inventory_id, quantity, unit_of_measure FROM product_inventory LIMIT 1"));
    }

    @Test
    void anIngredientIsOnlyOnceInARecipe() throws Exception {
        var row = db.queryForMap("SELECT inventory_id, unit_of_measure FROM product_inventory WHERE product_id = ? LIMIT 1", SEGUNDO);
        Response repeated = call("POST", "/product-inventory", "{\"productId\":" + SEGUNDO + ",\"inventoryId\":" + row.get("inventory_id")
                + ",\"quantity\":1,\"unitOfMeasure\":\"" + row.get("unit_of_measure") + "\"}", admin);
        assertEquals(409, repeated.status(), repeated.text());
        assertTrue(repeated.text().contains("ya está en la receta"), repeated.text());
    }

    // ── Utilidades ───────────────────────────────────────────────────

    private Response openShift() throws Exception {
        Long employee = db.queryForObject("SELECT MIN(id) FROM employees", Long.class);
        return call("POST", "/shifts/open", "{\"employeeId\":" + employee + ",\"initialAmount\":100}", cajero);
    }

    private Response closeShift(String body) throws Exception {
        Long shift = db.queryForObject("SELECT id FROM cash_shift WHERE status = 'OPEN'", Long.class);
        return call("PATCH", "/shifts/" + shift + "/close", body, cajero);
    }

    private long paymentOf(String order) {
        return db.queryForObject("SELECT id FROM payments WHERE order_id = ?", Long.class, order);
    }

    private double quantity(long inventoryId) {
        return db.queryForObject("SELECT quantity FROM inventory WHERE id = ?", Double.class, inventoryId);
    }

    private Response separar(String owner, String... items) throws Exception {
        return call("POST", "/separaciones", "{" + owner + ",\"items\":[" + String.join(",", items) + "]}", mesero);
    }

    private Response separacion(long id, String status) throws Exception {
        return call("PATCH", "/separaciones/" + id + "/estado", "{\"status\":\"" + status + "\"}", mesero);
    }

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

    private String deliveredOrder() throws Exception {
        int table = db.queryForObject("SELECT MIN(id) FROM tables WHERE status = 'AVAILABLE'", Integer.class);
        String id = createOrder(table, item(SEGUNDO, 1));
        advance(id, "DELIVERED");
        return id;
    }

    /** Lleva el pedido por todos los estados hasta el indicado. */
    private void advance(String id, String target) throws Exception {
        for (String next : List.of("PREPARING", "READY", "DELIVERED")) {
            Response response = status(id, next, next.equals("DELIVERED") ? mesero : cocinero);
            assertEquals(200, response.status(), response.text());
            if (next.equals(target)) return;
        }
    }

    private Response cancel(String id, String token) throws Exception {
        return call("PATCH", "/orders/status", "{\"orderId\":\"" + id + "\",\"status\":\"CANCELLED\",\"reason\":\" Se fueron \"}", token);
    }

    private Response serve(String id, int quantity) throws Exception {
        Long line = db.queryForObject("SELECT MIN(id) FROM product_order WHERE order_id = ?", Long.class, id);
        return call("PATCH", "/orders/product-orders/serve",
                "{\"orderId\":\"" + id + "\",\"productOrderId\":" + line + ",\"quantity\":" + quantity + "}", cocinero);
    }

    private Response payCash(String orderId) throws Exception {
        return pay(orderId, "CASH", cajero);
    }

    private Response pay(String orderId, String type, String token) throws Exception {
        return call("POST", "/payments", "{\"orderId\":\"" + orderId + "\",\"paymentType\":\"" + type + "\",\"amount\":1}", token);
    }

    private static String walletQr(String mime, byte[] content) {
        return "{\"image\":\"data:" + mime + ";base64," + Base64.getEncoder().encodeToString(content) + "\"}";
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
