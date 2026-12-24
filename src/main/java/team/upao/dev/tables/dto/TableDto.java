package team.upao.dev.tables.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import lombok.*;

/** Datos editables de una mesa. El estado no va aquí: lo deciden sus pedidos. */
@Getter @Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class TableDto {

    @NotNull(message = "El número de mesa es obligatorio")
    @Pattern(regexp = "[1-9]\\d{0,2}", message = "El número de mesa debe estar entre 1 y 999")
    private String number;

    @NotNull(message = "La capacidad es obligatoria")
    @Min(value = 1, message = "La capacidad mínima es 1 persona")
    @Max(value = 50, message = "La capacidad máxima es 50 personas")
    private Integer capacity;

    @NotNull(message = "El piso es obligatorio")
    @Min(value = 1, message = "El piso mínimo es 1")
    @Max(value = 20, message = "El piso máximo es 20")
    private Integer floor;
}
