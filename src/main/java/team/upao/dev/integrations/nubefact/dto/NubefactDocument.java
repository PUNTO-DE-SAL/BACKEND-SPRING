package team.upao.dev.integrations.nubefact.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.Builder;

import java.math.BigDecimal;
import java.util.List;

/** Boleta o factura con los nombres del manual de Nubefact (generar_comprobante). */
@Builder
@JsonInclude(JsonInclude.Include.NON_NULL)
public record NubefactDocument(
        @JsonProperty("operacion") String operation,
        @JsonProperty("tipo_de_comprobante") int type,
        @JsonProperty("serie") String series,
        @JsonProperty("numero") int number,
        @JsonProperty("sunat_transaction") int sunatTransaction,
        @JsonProperty("cliente_tipo_de_documento") String customerDocType,
        @JsonProperty("cliente_numero_de_documento") String customerDocument,
        @JsonProperty("cliente_denominacion") String customerName,
        @JsonProperty("cliente_direccion") String customerAddress,
        @JsonProperty("cliente_email") String customerEmail,
        @JsonProperty("fecha_de_emision") String issueDate,
        @JsonProperty("moneda") int currency,
        @JsonProperty("porcentaje_de_igv") BigDecimal igvRate,
        @JsonProperty("total_gravada") BigDecimal totalTaxable,
        @JsonProperty("total_exonerada") BigDecimal totalExempt,
        @JsonProperty("total_inafecta") BigDecimal totalUnaffected,
        @JsonProperty("total_igv") BigDecimal totalIgv,
        @JsonProperty("total") BigDecimal total,
        @JsonProperty("enviar_automaticamente_a_la_sunat") boolean sendToSunat,
        @JsonProperty("enviar_automaticamente_al_cliente") boolean sendToCustomer,
        @JsonProperty("items") List<Item> items
) {
    @Builder
    public record Item(
            @JsonProperty("unidad_de_medida") String unit,
            @JsonProperty("codigo") String code,
            @JsonProperty("descripcion") String description,
            @JsonProperty("cantidad") int quantity,
            @JsonProperty("valor_unitario") BigDecimal unitValue,
            @JsonProperty("precio_unitario") BigDecimal unitPrice,
            @JsonProperty("subtotal") BigDecimal subtotal,
            @JsonProperty("tipo_de_igv") int igvType,
            @JsonProperty("igv") BigDecimal igv,
            @JsonProperty("total") BigDecimal total,
            @JsonProperty("anticipo_regularizacion") boolean advance
    ) {}
}
