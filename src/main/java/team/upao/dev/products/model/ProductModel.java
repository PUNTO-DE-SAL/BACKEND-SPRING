package team.upao.dev.products.model;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import jakarta.persistence.*;
import lombok.*;

import team.upao.dev.inventory.model.InventoryModel;
import team.upao.dev.inventory.model.ProductInventoryModel;
import java.util.ArrayList;
import java.util.List;

@Getter
@Setter
@AllArgsConstructor
@NoArgsConstructor
@Builder
@Entity
@Table(name = "product", indexes = {
                @Index(name = "idx_product_name", columnList = "name"),
                @Index(name = "idx_product_type_id", columnList = "product_type_id")
})
public class ProductModel {
        @Id
        @GeneratedValue(strategy = GenerationType.IDENTITY)
        private Long id;

        @Column(nullable = false)
        private String name;

        @Column(nullable = false)
        private String description;

        @Column(nullable = false)
        @JdbcTypeCode(SqlTypes.NUMERIC)
        private Double price;

        @Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT TRUE")
        @Builder.Default
        private Boolean active = true;

        @Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT TRUE")
        @Builder.Default
        private Boolean available = true;

        /** Se vende sin descontar insumos; su receta se conserva para cuando se desmarque. Solo platos. */
        @Column(nullable = false)
        @Builder.Default
        private Boolean withoutRecipe = false;

        @Column
        private String imageUrl;

        @ManyToOne
        @JoinColumn(name = "product_type_id", nullable = false)
        private ProductTypeModel productType;

        /**
         * Vínculo directo al registro de inventario para bebidas y descartables.
         * NULL para platos (que usan product_inventory para sus recetas).
         * Permite obtener el stock sin depender de coincidencia de nombres.
         */
        @ManyToOne(fetch = FetchType.EAGER)
        @JoinColumn(name = "inventory_id", nullable = true)
        private InventoryModel inventoryItem;
}
