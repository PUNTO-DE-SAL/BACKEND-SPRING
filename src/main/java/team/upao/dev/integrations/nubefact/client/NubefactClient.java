package team.upao.dev.integrations.nubefact.client;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import team.upao.dev.integrations.nubefact.dto.NubefactInvoiceRequestDto;
import team.upao.dev.integrations.nubefact.dto.NubefactReceiptRequestDto;

import java.net.URI;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Slf4j
@Component
public class NubefactClient {
    private final RestClient restClient = RestClient.create();

    @Value("${nubefact.api.url}")
    private String apiUrl;

    @Value("${nubefact.api.token}")
    private String apiToken;

    public ResponseEntity<String> sendInvoice(NubefactInvoiceRequestDto invoiceRequest) {
        return sendToNubefact(invoiceRequest);
    }

    public ResponseEntity<String> sendReceipt(NubefactReceiptRequestDto invoiceRequest) {
        return sendToNubefact(invoiceRequest);
    }

    public ResponseEntity<String> sendCreditNote(Object creditNoteRequest) {
        return sendToNubefact(creditNoteRequest);
    }

    public ResponseEntity<String> sendDebitNote(Object debitNoteRequest) {
        return sendToNubefact(debitNoteRequest);
    }

    public ResponseEntity<String> sendGuide(Object guideRequest) {
        return sendToNubefact(guideRequest);
    }

    private ResponseEntity<String> sendToNubefact(Object request) {
        ResponseEntity<String> response;
        try {
            response = restClient.post()
                    .uri(URI.create(apiUrl))
                    .header(HttpHeaders.AUTHORIZATION, "Token token=\"" + apiToken + "\"")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .retrieve()
                    .toEntity(String.class);
        } catch (RestClientResponseException e) {
            throw rejected(e.getResponseBodyAsString());
        }
        if (response.getBody() != null && response.getBody().contains("\"errors\"")) {
            throw rejected(response.getBody());
        }
        return response;
    }

    private static final Pattern ERRORS = Pattern.compile("\"errors\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");

    /** El motivo del rechazo se muestra al cajero para que pueda corregir los datos. */
    private static IllegalArgumentException rejected(String body) {
        log.error("Nubefact rechazó el comprobante: {}", body);
        Matcher matcher = ERRORS.matcher(body == null ? "" : body);
        return new IllegalArgumentException("Nubefact rechazó el comprobante"
                + (matcher.find() ? ": " + matcher.group(1) : ""));
    }
}
