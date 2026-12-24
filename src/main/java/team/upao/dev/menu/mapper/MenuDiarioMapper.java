package team.upao.dev.menu.mapper;

import org.springframework.stereotype.Component;
import team.upao.dev.menu.dto.MenuDiarioItemResponseDto;
import team.upao.dev.menu.model.MenuDiarioItemModel;

import java.util.List;
import java.util.Map;

@Component
public class MenuDiarioMapper {

    public MenuDiarioItemResponseDto toDto(MenuDiarioItemModel model, int usedPortions) {
        return MenuDiarioItemResponseDto.builder()
                .id(model.getId())
                .productId(model.getProduct().getId())
                .productName(model.getProduct().getName())
                .productType(model.getProduct().getProductType() != null
                        ? model.getProduct().getProductType().getName()
                        : null)
                .imageUrl(model.getProduct().getImageUrl())
                .productPrice(model.getProduct().getPrice())
                .date(model.getDate())
                .estimatedPortions(model.getEstimatedPortions())
                .usedPortions(usedPortions)
                .remainingPortions(model.getEstimatedPortions() - usedPortions)
                .soldOut(usedPortions >= model.getEstimatedPortions())
                .build();
    }

    public List<MenuDiarioItemResponseDto> toDto(List<MenuDiarioItemModel> models, Map<Long, Integer> usedPortions) {
        return models.stream()
                .map(model -> toDto(model, usedPortions.getOrDefault(model.getProduct().getId(), 0)))
                .toList();
    }
}
