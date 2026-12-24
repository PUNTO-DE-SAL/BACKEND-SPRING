package team.upao.dev.websocket.dto;

import team.upao.dev.inventory.enums.UnitOfMeasure;

import java.math.BigDecimal;

/** Un insumo llegó a su stock mínimo o se agotó. Publicado en /topic/inventory. */
public record WsStockEvent(String type, Long inventoryId, String name, BigDecimal quantity, UnitOfMeasure unitOfMeasure) {}
