package team.upao.dev.menu.service.impl;

import team.upao.dev.common.utils.BusinessTime;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import team.upao.dev.exceptions.ResourceNotFoundException;
import team.upao.dev.menu.dto.MenuDiarioItemRequestDto;
import team.upao.dev.menu.dto.MenuDiarioItemResponseDto;
import team.upao.dev.menu.mapper.MenuDiarioMapper;
import team.upao.dev.menu.model.MenuDiarioItemModel;
import team.upao.dev.menu.repository.IMenuDiarioItemRepository;
import team.upao.dev.menu.service.MenuDiarioService;
import team.upao.dev.products.model.ProductModel;
import team.upao.dev.products.service.ProductService;
import team.upao.dev.websocket.SoldOutNotifier;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

@Slf4j
@Service
@RequiredArgsConstructor
public class MenuDiarioServiceImpl implements MenuDiarioService {

    private final IMenuDiarioItemRepository menuDiarioItemRepository;
    private final ProductService productService;
    private final MenuDiarioMapper mapper;
    private final SoldOutNotifier soldOutNotifier;

    @Override
    @Transactional
    public List<MenuDiarioItemResponseDto> saveForToday(List<MenuDiarioItemRequestDto> items) {
        LocalDate today = BusinessTime.today();

        // Sin porciones el producto queda sin límite para el día
        items.stream().filter(dto -> dto.getEstimatedPortions() == 0)
                .forEach(dto -> menuDiarioItemRepository.findByProductIdAndDate(dto.getProductId(), today)
                        .ifPresent(menuDiarioItemRepository::delete));

        List<MenuDiarioItemModel> saved = items.stream().filter(dto -> dto.getEstimatedPortions() > 0).map(dto -> {
            ProductModel product = productService.findModelById(dto.getProductId());

            MenuDiarioItemModel model = menuDiarioItemRepository
                    .findByProductIdAndDate(dto.getProductId(), today)
                    .orElseGet(() -> MenuDiarioItemModel.builder()
                            .product(product)
                            .date(today)
                            .build());

            model.setEstimatedPortions(dto.getEstimatedPortions());
            return menuDiarioItemRepository.save(model);
        }).toList();

        soldOutNotifier.changed();
        log.info("Menú diario actualizado: {} productos para {}", saved.size(), today);
        return mapper.toDto(saved, usedPortions(today));
    }

    @Override
    @Transactional(readOnly = true)
    public List<MenuDiarioItemResponseDto> findToday() {
        return findByDate(BusinessTime.today());
    }

    @Override
    @Transactional(readOnly = true)
    public List<MenuDiarioItemResponseDto> findByDate(LocalDate date) {
        return mapper.toDto(menuDiarioItemRepository.findAllByDateOrderByProductId(date), usedPortions(date));
    }

    @Override
    @Transactional
    public MenuDiarioItemResponseDto updatePortions(Long id, Integer estimatedPortions) {
        MenuDiarioItemModel model = findModelById(id);

        int used = usedPortions(model.getDate()).getOrDefault(model.getProduct().getId(), 0);
        if (estimatedPortions < used) {
            throw new IllegalArgumentException(
                    "Las porciones estimadas (" + estimatedPortions +
                    ") no pueden ser menores a las ya usadas (" + used + ")");
        }

        model.setEstimatedPortions(estimatedPortions);
        soldOutNotifier.changed();
        return mapper.toDto(menuDiarioItemRepository.save(model), used);
    }

    @Override
    @Transactional
    public String remove(Long id) {
        MenuDiarioItemModel model = findModelById(id);
        menuDiarioItemRepository.delete(model);
        soldOutNotifier.changed();
        return "Producto retirado del menú diario";
    }

    @Override
    @Transactional
    public void requirePortions(Map<Long, Integer> units, LocalDate date) {
        List<MenuDiarioItemModel> limited = new TreeMap<>(units).keySet().stream()
                .flatMap(productId -> menuDiarioItemRepository.findForUpdate(productId, date).stream()).toList();
        if (limited.isEmpty()) return;

        Map<Long, Integer> used = usedPortions(date);
        for (MenuDiarioItemModel item : limited) {
            Long productId = item.getProduct().getId();
            int left = item.getEstimatedPortions() - used.getOrDefault(productId, 0);
            if (units.get(productId) > left) {
                throw new IllegalArgumentException(left <= 0
                        ? "Ya no quedan porciones de " + item.getProduct().getName()
                        : "Solo quedan " + left + " porciones de " + item.getProduct().getName());
            }
        }
    }

    /** Porciones del día ya pedidas o separadas, por producto. */
    private Map<Long, Integer> usedPortions(LocalDate date) {
        Map<Long, Integer> used = new HashMap<>();
        Stream.concat(
                menuDiarioItemRepository.findOrderedPortions(BusinessTime.startOfDay(date), BusinessTime.startOfDay(date.plusDays(1))).stream(),
                menuDiarioItemRepository.findReservedPortions(date).stream()
        ).forEach(row -> used.merge(row.getProductId(), row.getUnits().intValue(), Integer::sum));
        return used;
    }

    private MenuDiarioItemModel findModelById(Long id) {
        return menuDiarioItemRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Ítem de menú no encontrado con id: " + id));
    }
}
