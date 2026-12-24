package team.upao.dev;

import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import team.upao.dev.integrations.nubefact.client.NubefactClient;
import team.upao.dev.integrations.nubefact.dto.NubefactItemDto;

import static org.junit.jupiter.api.Assertions.*;

class NubefactClientTest {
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

    @Test
    void sendsJsonWithNubefactNamesAndToken() throws Exception {
        server.enqueue(new MockResponse().setBody("{\"numero\":1}").setHeader("Content-Type", "application/json"));

        String body = client.sendGuide(NubefactItemDto.builder().unidadDeMedida("NIU").valorUnitario(8.47).build()).getBody();

        RecordedRequest request = server.takeRequest();
        String sent = request.getBody().readUtf8();
        assertEquals("{\"numero\":1}", body);
        assertEquals("POST", request.getMethod());
        assertEquals("Token token=\"abc\"", request.getHeader("Authorization"));
        assertTrue(sent.contains("\"unidad_de_medida\":\"NIU\"") && sent.contains("\"valor_unitario\":8.47"), sent);
    }

    @Test
    void showsTheRejectionReason() {
        server.enqueue(new MockResponse().setResponseCode(400)
                .setBody("{\"errors\":\"RUC no válido\",\"codigo\":20}").setHeader("Content-Type", "application/json;charset=utf-8"));

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class, () -> client.sendGuide("{}"));

        assertEquals("Nubefact rechazó el comprobante: RUC no válido", error.getMessage());
    }
}
