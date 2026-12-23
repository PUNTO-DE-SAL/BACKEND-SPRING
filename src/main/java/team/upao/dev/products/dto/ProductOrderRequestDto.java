package team.upao.dev.products.dto;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import lombok.*;

import java.util.UUID;

@Getter @Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ProductOrderRequestDto {
    @NotNull
    @Min(value = 1, message = "La cantidad debe ser al menos 1")
    private Integer quantity;

    /** Ignorado: el precio siempre sale del catálogo */
    private Double unitPrice;

    private Double subtotal;

    private UUID orderId;

    @NotNull
    private Long productId;
}
