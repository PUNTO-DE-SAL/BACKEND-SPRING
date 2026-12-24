package team.upao.dev.separaciones.mapper;

import org.springframework.stereotype.Component;
import team.upao.dev.separaciones.dto.SeparacionItemResponseDto;
import team.upao.dev.separaciones.dto.SeparacionOrderDto;
import team.upao.dev.separaciones.dto.SeparacionResponseDto;
import team.upao.dev.separaciones.model.SeparacionItemModel;
import team.upao.dev.separaciones.model.SeparacionModel;


@Component
public class SeparacionMapper {

    /** {@code order} es el pedido con el que se cobra, o null si no lo tiene. */
    public SeparacionResponseDto toDto(SeparacionModel model, SeparacionOrderDto order) {
        return SeparacionResponseDto.builder()
                .id(model.getId())
                .date(model.getDate())
                .pensionistaId(model.getPensionista() != null ? model.getPensionista().getId() : null)
                .pensionistaName(model.getPensionista() != null ? model.getPensionista().getCustomer().getName() : null)
                .customerId(model.getCustomer() != null ? model.getCustomer().getId() : null)
                .clientName(model.displayName())
                .status(model.getStatus())
                .totalPrice(model.getTotalPrice())
                .credits(model.getCredits())
                .orderId(order != null ? order.orderId() : null)
                .orderStatus(order != null ? order.orderStatus() : null)
                .notes(model.getNotes())
                .createdAt(model.getCreatedAt())
                .items(model.getItems().stream().map(this::toItemDto).toList())
                .build();
    }

    public SeparacionItemResponseDto toItemDto(SeparacionItemModel item) {
        return SeparacionItemResponseDto.builder()
                .id(item.getId())
                .productId(item.getProduct().getId())
                .productName(item.getProduct().getName())
                .productType(item.getProduct().getProductType() != null
                        ? item.getProduct().getProductType().getName()
                        : null)
                .quantity(item.getQuantity())
                .unitPrice(item.getUnitPrice())
                .build();
    }
}
