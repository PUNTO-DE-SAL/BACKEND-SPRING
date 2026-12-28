package team.upao.dev.orders.model;

import org.hibernate.type.SqlTypes;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonManagedReference;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.springframework.data.annotation.CreatedDate;
import org.springframework.data.annotation.LastModifiedDate;
import org.springframework.data.jpa.domain.support.AuditingEntityListener;
import team.upao.dev.orders.enums.OrderStatus;
import team.upao.dev.products.model.ProductOrderModel;
import team.upao.dev.separaciones.model.SeparacionModel;
import team.upao.dev.tables.model.TableModel;

import java.sql.Types;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@EntityListeners(AuditingEntityListener.class)
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
@Builder
@Entity
@Table(
        name = "orders",
        indexes = {
                @Index(name = "idx_orders_status_created_at", columnList = "order_status, created_at"),
                @Index(name = "idx_orders_table_id", columnList = "table_id")
        }
)
public class OrderModel {
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @JdbcTypeCode(Types.VARCHAR)
    @Column(name = "id", length = 36, nullable = false, updatable = false, columnDefinition = "VARCHAR(36)")
    private UUID id;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    @Builder.Default
    private OrderStatus orderStatus = OrderStatus.PENDING;

    @Column(nullable = false)
    private String comment;

    @Builder.Default
    @Column(nullable = false, columnDefinition = "BOOLEAN DEFAULT FALSE")
    private Boolean paid = false;

    @Column(nullable = false)
    private Integer totalItems;

    @Column(nullable = false)
    @JdbcTypeCode(SqlTypes.NUMERIC)
    private Double totalPrice;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "table_id")
    @JsonIgnore
    private TableModel table;

    /** Separación entregada que se cobra con este pedido, que entonces no tiene mesa. */
    @OneToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "separacion_id")
    @JsonIgnore
    private SeparacionModel separacion;

    /** A nombre de quién está un pedido sin mesa. */
    private String customerName;

    /** Sin mesa ni separación: se prepara y se cobra como cualquier otro. */
    public boolean isTakeaway() {
        return table == null && separacion == null;
    }

    /** Aumenta cada vez que se editan sus productos o su comentario. */
    @Builder.Default
    @Column(nullable = false)
    private Integer revision = 0;

    @Builder.Default
    @OneToMany(mappedBy = "order", fetch = FetchType.LAZY, cascade = CascadeType.ALL, orphanRemoval = true)
    @JsonManagedReference("order-productOrders")
    @JsonIgnore
    private List<ProductOrderModel> productOrders = new ArrayList<>();

    @Builder.Default
    @OneToMany(mappedBy = "order", fetch = FetchType.LAZY, cascade = CascadeType.ALL)
    @JsonManagedReference("order-employees")
    @JsonIgnore
    private List<OrderEmployeeModel> ordersEmployee = new ArrayList<>();

    @Column(nullable = false)
    @CreatedDate
    private Instant createdAt;

    @Column(nullable = false)
    @LastModifiedDate
    private Instant updatedAt;

    private Instant paidAt;

    /** Última vez que volvió a cocina por platos agregados: su turno cuenta desde entonces. */
    private Instant returnedToKitchenAt;

    @Column(length = 200)
    private String cancelReason;

    /** Usuario que canceló. */
    private String cancelledBy;

    private Instant cancelledAt;
}
