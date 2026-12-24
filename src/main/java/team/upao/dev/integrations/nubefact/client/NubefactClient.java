package team.upao.dev.integrations.nubefact.client;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import team.upao.dev.exceptions.NubefactRejectedException;
import team.upao.dev.exceptions.NubefactUnavailableException;
import team.upao.dev.integrations.nubefact.dto.NubefactDocument;
import team.upao.dev.integrations.nubefact.dto.NubefactReference;
import team.upao.dev.integrations.nubefact.dto.NubefactReply;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * Todas las operaciones son un POST a la ruta de la cuenta.
 * Distingue un rechazo claro de una falta de respuesta, porque en el segundo caso el comprobante pudo emitirse.
 */
@Slf4j
@Component
public class NubefactClient {
    private static final int UNKNOWN_ERROR = 40;

    private final ObjectMapper json = new ObjectMapper();
    private final RestClient restClient;

    @Value("${nubefact.api.url:}")
    private String apiUrl;

    @Value("${nubefact.api.token:}")
    private String apiToken;

    public NubefactClient() {
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build());
        factory.setReadTimeout(Duration.ofSeconds(30));
        this.restClient = RestClient.builder().requestFactory(factory).build();
    }

    public NubefactReply issue(NubefactDocument document) {
        return post(document);
    }

    public NubefactReply operate(NubefactReference reference) {
        return post(reference);
    }

    private NubefactReply post(Object request) {
        record Raw(int status, String body) {}
        Raw raw;
        try {
            raw = restClient.post()
                    .uri(URI.create(apiUrl.trim()))
                    .header(HttpHeaders.AUTHORIZATION, "Token token=\"" + apiToken.trim() + "\"")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .exchange((sent, response) -> new Raw(response.getStatusCode().value(),
                            new String(response.getBody().readAllBytes(), StandardCharsets.UTF_8)));
        } catch (RestClientException e) {
            log.warn("Nubefact no respondió: {}", e.getMessage());
            throw new NubefactUnavailableException(e);
        }

        JsonNode body = parse(raw.body());
        if (body != null && body.has("errors")) {
            int code = body.path("codigo").asInt(0);
            log.warn("Nubefact respondió {} con el error {}: {}", raw.status(), code, body.path("errors").asString(""));
            if (code == UNKNOWN_ERROR || raw.status() >= 500) throw new NubefactUnavailableException(null);
            throw new NubefactRejectedException(code, body.path("errors").asString(""));
        }
        if (raw.status() == 401 || raw.status() == 403 || raw.status() == 404) {
            throw new NubefactRejectedException(0, "revisa la ruta y el token de la cuenta");
        }
        if (raw.status() != 200 && raw.status() != 201 || body == null) {
            log.warn("Respuesta inesperada de Nubefact: HTTP {}", raw.status());
            throw new NubefactUnavailableException(null);
        }
        return new NubefactReply(body);
    }

    private JsonNode parse(String body) {
        try {
            JsonNode node = json.readTree(body);
            return node != null && node.isObject() ? node : null;
        } catch (JacksonException e) {
            return null;
        }
    }
}
