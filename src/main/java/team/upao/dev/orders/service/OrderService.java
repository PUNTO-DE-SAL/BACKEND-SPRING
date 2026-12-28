package team.upao.dev.orders.service;

import team.upao.dev.common.dto.PaginationRequestDto;
import team.upao.dev.common.dto.PaginationResponseDto;
import team.upao.dev.orders.dto.ChangeOrderStatusDto;
import team.upao.dev.orders.dto.OrderRequestDto;
import team.upao.dev.orders.dto.OrderResponseDto;
import team.upao.dev.orders.dto.ServeProductOrderRequestDto;
import team.upao.dev.orders.enums.OrderStatus;
import team.upao.dev.orders.model.OrderModel;
import team.upao.dev.separaciones.model.SeparacionModel;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public interface OrderService {
    // Create
    OrderResponseDto create(OrderRequestDto order);
    /** Pedido por cobrar de una separación que se acaba de entregar. */
    void createFromSeparacion(SeparacionModel separacion);
    OrderResponseDto serveProductOrder(ServeProductOrderRequestDto request);

    // Read
    PaginationResponseDto<OrderResponseDto> findAll(PaginationRequestDto requestDto, List<OrderStatus> statuses, String tableNumber, boolean takeaway, LocalDate from, LocalDate to);
    PaginationResponseDto<OrderResponseDto> findAllByArrayStatus(PaginationRequestDto requestDto, List<OrderStatus> status);
    PaginationResponseDto<OrderResponseDto> findAllByTablesAndStatus(PaginationRequestDto requestDto, List<Long> tableIds, List<OrderStatus> status);
    OrderResponseDto findById(UUID id);
    PaginationResponseDto<OrderResponseDto> findAllByTableId(PaginationRequestDto requestDto, Long tableId);
    PaginationResponseDto<OrderResponseDto> findAllByTableNumber(PaginationRequestDto requestDto, String number);
    OrderModel findModelById(UUID id);
    OrderModel findModelByOrderIdInPayment(UUID id);

    // Update
    OrderResponseDto update(UUID id, OrderRequestDto order);
    OrderResponseDto changeStatus(ChangeOrderStatusDto changeOrderStatusDto);

    // Delete
    String delete(UUID id);

    /** Pedido bloqueado hasta el fin de la transacción en curso. */
    OrderModel findModelByIdForUpdate(UUID id);

    /** Marca como pagado un pedido cuyo pago ya fue registrado y libera la mesa. */
    void markAsPaid(OrderModel order);

    /** Devuelve a "por cobrar" un pedido cuyo pago se eliminó. */
    void revertPayment(OrderModel order);
}
