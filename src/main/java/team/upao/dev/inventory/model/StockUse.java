package team.upao.dev.inventory.model;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import lombok.*;
import team.upao.dev.inventory.enums.UnitOfMeasure;

import java.math.BigDecimal;

/** Insumo que ya descontó una línea de un pedido o de una separación. */
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@EqualsAndHashCode
@Embeddable
public class StockUse {
    @Column(name = "inventory_id", nullable = false)
    private Long inventoryId;

    @Column(nullable = false, precision = 15, scale = 6)
    private BigDecimal quantity;

    @Enumerated(EnumType.STRING)
    @Column(name = "unit_of_measure", nullable = false, length = 50)
    private UnitOfMeasure unitOfMeasure;
}
