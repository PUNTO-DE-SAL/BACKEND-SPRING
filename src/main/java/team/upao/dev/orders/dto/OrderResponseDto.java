package team.upao.dev.orders.dto;

import jakarta.validation.constraints.NotNull;
import lombok.Builder;
import lombok.Getter;
import lombok.Setter;
import team.upao.dev.orders.enums.OrderStatus;
import team.upao.dev.products.dto.ProductOrderResponseDto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Getter @Setter
@Builder
public class OrderResponseDto {
    private UUID id;

    private OrderStatus orderStatus;

    private String comment;

    private Boolean paid;

    /** Sin mesa en los pedidos para llevar y en los que cobran una separación. */
    private Long tableId;

    private String tableNumber;

    private Long separacionId;
    private String customerName;

    private Integer revision;

    private Integer totalItems;

    private Double totalPrice;

    private Instant createdAt;
    private Instant updatedAt;
    private Instant paidAt;
    private Instant returnedToKitchenAt;

    private String cancelReason;
    private String cancelledBy;
    private Instant cancelledAt;

    @NotNull
    private List<ProductOrderResponseDto> productOrders;

    @NotNull
    private List<OrderEmployeeResponseDto> orderEmployees;
}
