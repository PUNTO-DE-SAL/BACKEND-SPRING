package team.upao.dev.integrations.culqi.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import team.upao.dev.payments.dto.PaymentRequestDto;

@Builder
@Data
@AllArgsConstructor
public class CulqiOrderRequestDto {
    /** Lo calcula el servidor a partir del pedido; se ignora el valor recibido */
    private Integer amount;

    @NotBlank
    @Size(min = 3, max = 3)
    @Pattern(regexp = "^(?i)[A-Z]{3}$")
    private String currencyIsoCode;

    @NotBlank
    @Size(min = 5, max = 80)
    private String description;

    /** Id del pedido */
    @NotNull
    @org.hibernate.validator.constraints.UUID(message = "orderNumber debe ser el id del pedido")
    private String orderNumber;

    @NotBlank
    private String expirationDate;

    @NotNull
    private Boolean confirm;

    @Valid
    @NotNull
    private ClientDetailsRequestDTO clientDetailsRequest;

    private PaymentRequestDto.Metadata metadata;
}
