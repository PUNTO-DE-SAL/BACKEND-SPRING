package team.upao.dev.products.model;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import com.fasterxml.jackson.annotation.JsonBackReference;
import jakarta.persistence.*;
import lombok.*;
import team.upao.dev.inventory.model.StockUse;
import team.upao.dev.orders.model.OrderModel;

import java.util.ArrayList;
import java.util.List;


@Getter @Setter
@AllArgsConstructor @NoArgsConstructor
@Builder
@Entity
@Table(
        name = "product_order",
        indexes = @Index(name = "idx_product_order_product_id", columnList = "product_id")
)
public class ProductOrderModel {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private Integer quantity;

    @Column(nullable = false)
    @JdbcTypeCode(SqlTypes.NUMERIC)
    private Double unitPrice;

    @Column(nullable = false)
    @JdbcTypeCode(SqlTypes.NUMERIC)
    private Double subtotal;

    @Column(nullable = false)
    @Builder.Default
    private Integer servedQuantity = 0;

    /** Tipo del producto al venderlo: decide el precio aunque luego cambie de categoría. */
    @Column(length = 255)
    private String productType;

    /** Insumos descontados por esta línea. */
    @Builder.Default
    @ElementCollection
    @CollectionTable(name = "product_order_stock", joinColumns = @JoinColumn(name = "product_order_id"))
    private List<StockUse> stockUses = new ArrayList<>();

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "order_id", nullable = false)
    private OrderModel order;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "product_id", nullable = false)
    @JsonBackReference("order-productOrders")
    private ProductModel product;

    /** Las ventas anteriores a este dato usan el tipo actual del producto. */
    public String typeName() {
        if (productType != null) return productType;
        return product == null || product.getProductType() == null ? null : product.getProductType().getName();
    }
}
