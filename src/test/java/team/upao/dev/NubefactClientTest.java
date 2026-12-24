package team.upao.dev;

import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import okhttp3.mockwebserver.SocketPolicy;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import team.upao.dev.exceptions.NubefactRejectedException;
import team.upao.dev.exceptions.NubefactUnavailableException;
import team.upao.dev.integrations.nubefact.client.NubefactClient;
import team.upao.dev.integrations.nubefact.dto.NubefactReference;
import team.upao.dev.integrations.nubefact.dto.NubefactReply;

import static org.junit.jupiter.api.Assertions.*;

class NubefactClientTest {
    private static final NubefactReference QUERY = new NubefactReference("consultar_comprobante", 2, "BBB1", 7, null);

    private final MockWebServer server = new MockWebServer();
    private final NubefactClient client = new NubefactClient();

    @BeforeEach
    void setUp() throws Exception {
        server.start();
        ReflectionTestUtils.setField(client, "apiUrl", server.url("/api").toString());
        ReflectionTestUtils.setField(client, "apiToken", "abc");
    }

    @AfterEach
    void tearDown() throws Exception {
        server.shutdown();
    }

    private void reply(int status, String body) {
        server.enqueue(new MockResponse().setResponseCode(status).setBody(body).setHeader("Content-Type", "application/json;charset=utf-8"));
    }

    @Test
    void sendsJsonWithNubefactNamesAndToken() throws Exception {
        reply(200, "{\"aceptada_por_sunat\":true}");
        assertTrue(client.operate(QUERY).accepted());

        RecordedRequest request = server.takeRequest();
        assertEquals("POST", request.getMethod());
        assertEquals("Token token=\"abc\"", request.getHeader("Authorization"));
        assertEquals("{\"operacion\":\"consultar_comprobante\",\"tipo_de_comprobante\":2,\"serie\":\"BBB1\",\"numero\":7}",
                request.getBody().readUtf8());
    }

    @Test
    void showsTheRejectionReason() {
        reply(400, "{\"errors\":\"RUC no válido\",\"codigo\":21}");
        var error = assertThrows(NubefactRejectedException.class, () -> client.operate(QUERY));
        assertEquals("Nubefact rechazó la operación: RUC no válido", error.getMessage());
        assertEquals(21, error.getCode());
    }

    @Test
    void doubtfulAnswersAreNotTreatedAsRejections() throws Exception {
        reply(500, "{\"errors\":\"error interno\",\"codigo\":40}");
        reply(502, "<html>");
        reply(200, "no es json");
        server.enqueue(new MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST));
        for (int i = 0; i < 4; i++) {
            assertThrows(NubefactUnavailableException.class, () -> client.operate(QUERY));
        }
        // Sin reintentos automáticos: repetir un envío podría emitir dos veces
        assertEquals(4, server.getRequestCount());
    }

    @Test
    void readsSunatAnswer() {
        reply(200, "{\"aceptada_por_sunat\":false,\"sunat_responsecode\":\"2335\",\"sunat_soap_error\":\"\",\"sunat_description\":\"XML alterado\"}");
        reply(200, "{\"aceptada_por_sunat\":false,\"sunat_responsecode\":\"0109\",\"sunat_soap_error\":\"SUNAT caída\"}");
        NubefactReply rejected = client.operate(QUERY);
        assertTrue(rejected.rejectedBySunat());
        assertEquals("XML alterado", rejected.message());
        assertFalse(client.operate(QUERY).rejectedBySunat());
    }
}
