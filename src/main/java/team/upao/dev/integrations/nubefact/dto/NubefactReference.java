package team.upao.dev.integrations.nubefact.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

/** Operación sobre un comprobante ya emitido: consultarlo, anularlo o consultar su anulación. */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record NubefactReference(
        @JsonProperty("operacion") String operation,
        @JsonProperty("tipo_de_comprobante") int type,
        @JsonProperty("serie") String series,
        @JsonProperty("numero") int number,
        @JsonProperty("motivo") String reason
) {}
