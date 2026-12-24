package team.upao.dev.payments.dto;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotNull;
import lombok.*;
import team.upao.dev.payments.enums.PaymentType;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Al registrar un cobro solo se usan orderId, paymentType, customerId y description:
 * monto, estado y fechas los define el servidor. El resto de campos transporta la
 * respuesta de Culqi.
 */
@Getter
@Setter
@Builder
@AllArgsConstructor
@NoArgsConstructor
public class PaymentRequestDto {
    private String provider;

    private String externalId;

    /** En céntimos */
    private Integer amount;

    private String currencyCode;

    private String description;

    @NotNull(message = "Order ID is required")
    private UUID orderId;

    /** Opcional: un cobro en efectivo puede no tener cliente */
    private Long customerId;

    @NotNull(message = "Payment type is required")
    private PaymentType paymentType;

    private String state;

    private BigDecimal totalFee;

    private BigDecimal netAmount;

    private String qr;

    private String urlPe;

    private Instant creationDate;

    private Instant expirationDate;

    private Instant updatedAt;

    private Instant paidAt;

    private String rawResponse;

    @Data
    public static class Metadata {
        @JsonProperty("customer_id")
        Long customerId;
    }
}
