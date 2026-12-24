package team.upao.dev.separaciones.dto;

import team.upao.dev.orders.enums.OrderStatus;

import java.util.UUID;

/** Pedido con el que se cobra una separación entregada. */
public record SeparacionOrderDto(Long separacionId, UUID orderId, OrderStatus orderStatus) {}
