package team.upao.dev.products.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import team.upao.dev.common.utils.UnitConverter;
import team.upao.dev.inventory.model.InventoryModel;
import team.upao.dev.inventory.model.ProductInventoryModel;
import team.upao.dev.inventory.repository.IProductInventoryRepository;
import team.upao.dev.menu.dto.MenuDiarioItemResponseDto;
import team.upao.dev.menu.service.MenuDiarioService;

import java.math.BigDecimal;
import java.util.Set;
import java.util.TreeSet;

/**
 * Productos de los que un pedido nuevo no puede llevar ni una unidad: les falta stock, algún insumo
 * o porciones del día. Se calcula cada vez, con las reglas de los pedidos: al reponer dejan de estar.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SoldOutService {
    private final IProductInventoryRepository productInventoryRepository;
    private final MenuDiarioService menuDiarioService;

    @Transactional(readOnly = true)
    public Set<Long> findProductIds() {
        Set<Long> soldOut = new TreeSet<>();
        for (ProductInventoryModel ingredient : productInventoryRepository.findAllDeductible()) {
            if (!coversOneUnit(ingredient)) soldOut.add(ingredient.getProduct().getId());
        }
        menuDiarioService.findToday().stream()
                .filter(MenuDiarioItemResponseDto::getSoldOut)
                .forEach(item -> soldOut.add(item.getProductId()));
        return soldOut;
    }

    private static boolean coversOneUnit(ProductInventoryModel ingredient) {
        InventoryModel stock = ingredient.getInventory();
        try {
            BigDecimal needed = UnitConverter.convert(
                    ingredient.getQuantity(), ingredient.getUnitOfMeasure(), stock.getUnitOfMeasure());
            return stock.getQuantity().compareTo(needed) >= 0;
        } catch (IllegalArgumentException e) {
            // Una receta que no se puede calcular también hace que se rechace el pedido
            log.warn("Receta inválida del producto {}: {}", ingredient.getProduct().getId(), e.getMessage());
            return false;
        }
    }
}
