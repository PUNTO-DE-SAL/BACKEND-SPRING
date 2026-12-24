package team.upao.dev.integrations.nubefact.dto;

import tools.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.util.stream.Stream;

/** Respuesta de Nubefact a cualquiera de sus operaciones. */
public record NubefactReply(JsonNode json) {
    public boolean accepted() {
        return "true".equalsIgnoreCase(text("aceptada_por_sunat"));
    }

    public boolean voided() {
        return "true".equalsIgnoreCase(text("anulado"));
    }

    /** SUNAT rechaza con los códigos 2000 a 3999; el resto son excepciones que admiten reenvío u observaciones. */
    public boolean rejectedBySunat() {
        return !accepted() && text("sunat_responsecode").matches("[23]\\d{3}");
    }

    public String message() {
        return Stream.of("sunat_soap_error", "sunat_description", "sunat_note")
                .map(this::text).filter(value -> !value.isBlank()).findFirst().orElse(null);
    }

    /** Total del comprobante según su código QR (RUC|tipo|serie|número|IGV|total|...), o null si no viene. */
    public BigDecimal total() {
        String[] parts = text("cadena_para_codigo_qr").split("\\|");
        try {
            return parts.length > 5 ? new BigDecimal(parts[5].trim()) : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public String text(String field) {
        JsonNode node = json.path(field);
        return node.isMissingNode() || node.isNull() ? "" : node.asString("").trim();
    }
}
