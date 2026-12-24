package team.upao.dev.inventory.dto;

import team.upao.dev.inventory.enums.InventoryType;
import team.upao.dev.inventory.enums.UnitOfMeasure;
import jakarta.validation.constraints.DecimalMin;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import java.math.BigDecimal;

@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
public class InventoryUpdateDto {

    private String name;  // Nombre del insumo o producto

    private BigDecimal quantity;  // Cantidad disponible en inventario

    /** Cantidad que se veía al editar: con ella solo se aplica la diferencia y no se pisan las ventas de mientras. */
    private BigDecimal previousQuantity;

    private InventoryType type;  // Tipo: 'BEVERAGE', 'INGREDIENT', 'DISPOSABLE'

    private UnitOfMeasure unitOfMeasure;  // Unidad de medida (kg, litro, unidades de botella)

    @DecimalMin(value = "0", message = "El stock mínimo no puede ser negativo")
    private BigDecimal minStock;  // Avisar al llegar a esta cantidad
}
