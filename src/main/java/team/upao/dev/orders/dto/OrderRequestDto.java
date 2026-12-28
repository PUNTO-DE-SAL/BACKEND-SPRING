package team.upao.dev.orders.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.*;
import team.upao.dev.orders.enums.OrderStatus;
import team.upao.dev.products.dto.ProductOrderRequestDto;

import java.util.List;

@Getter @Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class OrderRequestDto {
    /** Ignorado: el estado solo cambia con PATCH /orders/status */
    private OrderStatus orderStatus;

    private String comment;

    /** Revisión que se leyó antes de editar; sin ella no se comprueba si alguien cambió el pedido. */
    private Integer revision;

    /** Sin mesa el pedido es para llevar y necesita un nombre. */
    private Long tableId;

    /** A nombre de quién es un pedido para llevar; con mesa se ignora. */
    @Size(max = 100, message = "El nombre admite hasta 100 caracteres")
    private String customerName;

    @Valid
    @NotEmpty(message = "El pedido debe tener al menos un producto")
    private List<ProductOrderRequestDto> productOrders;

    @NotNull
    private List<OrderEmployeeRequestDto> orderEmployees;
}
