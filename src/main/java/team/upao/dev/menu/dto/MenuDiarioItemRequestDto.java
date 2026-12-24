package team.upao.dev.menu.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import lombok.Getter;
import lombok.Setter;

@Getter @Setter
public class MenuDiarioItemRequestDto {

    @NotNull(message = "El producto es obligatorio")
    private Long productId;

    @NotNull(message = "Las porciones estimadas son obligatorias")
    /** Con 0 se quita el límite del producto. */
    @PositiveOrZero(message = "Las porciones no pueden ser negativas")
    private Integer estimatedPortions;
}
