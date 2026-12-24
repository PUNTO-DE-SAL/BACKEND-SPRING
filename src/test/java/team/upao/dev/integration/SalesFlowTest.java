package team.upao.dev.integration;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.QueueDispatcher;
import okhttp3.mockwebserver.RecordedRequest;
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
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;
import team.upao.dev.common.utils.BusinessTime;
import team.upao.dev.integrations.culqi.dto.CulqiOrderRequestDto;
import team.upao.dev.vouchers.config.BillingSettings;
import team.upao.dev.vouchers.enums.IgvPlan;
import team.upao.dev.vouchers.enums.VoucherType;
import team.upao.dev.vouchers.service.VoucherService;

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
        for (String table : List.of("vouchers", "payments", "product_order", "order_employee", "orders", "cash_shift", "tokens", "wallet_qr")) {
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

    @Test
    void deletingAPaymentLeavesTheOrderToBeChargedAgain() throws Exception {
        String id = createOrder(1, item(SEGUNDO, 1));
        advance(id, "DELIVERED");
        long payment = payCash(id).body().get("id").asLong();
        String next = createOrder(1, item(SEGUNDO, 1));

        assertEquals(403, call("DELETE", "/payments/" + payment, null, cajero).status());
        assertEquals(200, call("DELETE", "/payments/" + payment, null, admin).status());
        assertEquals("DELIVERED", orderStatus(id));
        assertFalse(db.queryForObject("SELECT paid FROM orders WHERE id = ?", Boolean.class, id));

        // Con dos pedidos abiertos, la mesa se libera al cerrar el último
        assertEquals(200, cancel(next, cajero).status());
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

    private long customer(String document, String address) {
        db.update("DELETE FROM customers WHERE document_number = ?", document);
        Long id = db.queryForObject("INSERT INTO persons (name, lastname, active, created_at, updated_at) VALUES ('Ana', 'Prueba', true, now(), now()) RETURNING id", Long.class);
        db.update("INSERT INTO customers (id, document_number, document_type, complete_address) VALUES (?, ?, ?, ?)",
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
        Long employee = call("GET", "/employees/options", null, cajero).body().get(0).get("id").asLong();
        String open = "{\"employeeId\":" + employee + ",\"initialAmount\":100}";
        JsonNode shift = call("POST", "/shifts/open", open, cajero).body();
        assertEquals(409, call("POST", "/shifts/open", open, cajero).status());

        payCash(deliveredOrder());
        // Yape/Plin no entra al cajón
        assertEquals(201, pay(deliveredOrder(), "PLIN", cajero).status());
        Response closed = call("PATCH", "/shifts/" + shift.get("id").asLong() + "/close", "{\"finalAmount\":110}", cajero);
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
