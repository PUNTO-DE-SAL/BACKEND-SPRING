package team.upao.dev.inventory.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import team.upao.dev.inventory.dto.ProductInventoryResponseDto;
import team.upao.dev.inventory.enums.UnitOfMeasure;
import team.upao.dev.inventory.model.InventoryModel;
import team.upao.dev.inventory.model.StockUse;
import team.upao.dev.inventory.repository.IInventoryRepository;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Descuenta los insumos de cada línea y anota cuáles fueron, para devolver los mismos aunque cambie la receta. */
@Slf4j
@Service
@RequiredArgsConstructor
public class StockLedger {
    private static final int SCALE = 6;

    private final ProductInventoryService productInventoryService;
    private final InventoryService inventoryService;
    private final IInventoryRepository inventoryRepository;

    /** Unidades de la línea antes y después. {@code uses} es lo que ya descontó y se actualiza aquí. */
    public record Change(Long productId, List<StockUse> uses, int before, int after) {}

    @Transactional
    public void apply(List<Change> changes) {
        // Ordenados por insumo: todos los bloquean en el mismo orden y no se interbloquean
        Map<Long, BigDecimal> net = new TreeMap<>();
        for (Change change : changes) {
            if (change.before() == change.after()) continue;
            // Las ventas anteriores a este registro no anotaron sus insumos: se toma la receta actual
            if (change.before() > 0 && change.uses().isEmpty()) take(change, change.before(), new TreeMap<>());

            if (change.after() > change.before()) take(change, change.after() - change.before(), net);
            else giveBack(change, net);
        }
        net.forEach((inventoryId, quantity) -> {
            if (quantity.signum() == 0) return;
            UnitOfMeasure unit = inventoryService.findModelById(inventoryId).getUnitOfMeasure();
            if (quantity.signum() > 0) inventoryService.deductStock(inventoryId, quantity, unit);
            else inventoryService.restoreStock(inventoryId, quantity.negate(), unit);
        });
    }

    private void take(Change change, int units, Map<Long, BigDecimal> net) {
        for (ProductInventoryResponseDto ingredient : productInventoryService.getDeductibleByProductId(change.productId())) {
            UnitOfMeasure unit = inventoryService.findModelById(ingredient.getInventoryId()).getUnitOfMeasure();
            BigDecimal quantity = convert(ingredient.getQuantity().multiply(BigDecimal.valueOf(units)),
                    ingredient.getUnitOfMeasure(), unit);
            net.merge(ingredient.getInventoryId(), quantity, BigDecimal::add);
            change.uses().removeIf(use -> use.getInventoryId().equals(ingredient.getInventoryId())
                    && !use.getUnitOfMeasure().isCompatible(unit));
            change.uses().stream()
                    .filter(use -> use.getInventoryId().equals(ingredient.getInventoryId()))
                    .findFirst()
                    .ifPresentOrElse(
                            use -> use.setQuantity(use.getQuantity().add(convert(quantity, unit, use.getUnitOfMeasure()))),
                            () -> change.uses().add(new StockUse(ingredient.getInventoryId(), quantity, unit)));
        }
    }

    private void giveBack(Change change, Map<Long, BigDecimal> net) {
        for (StockUse use : change.uses()) {
            BigDecimal part = change.after() == 0
                    ? use.getQuantity()
                    : use.getQuantity().multiply(BigDecimal.valueOf(change.before() - change.after()))
                            .divide(BigDecimal.valueOf(change.before()), SCALE, RoundingMode.HALF_UP);
            use.setQuantity(use.getQuantity().subtract(part));

            InventoryModel inventory = inventoryRepository.findById(use.getInventoryId()).orElse(null);
            if (inventory == null || !use.getUnitOfMeasure().isCompatible(inventory.getUnitOfMeasure())) {
                log.warn("No se devuelven {} {} del insumo {}: ya no existe o cambió de unidad",
                        part, use.getUnitOfMeasure().getSymbol(), use.getInventoryId());
                continue;
            }
            net.merge(use.getInventoryId(),
                    convert(part, use.getUnitOfMeasure(), inventory.getUnitOfMeasure()).negate(), BigDecimal::add);
        }
        if (change.after() == 0) change.uses().clear();
    }

    private static BigDecimal convert(BigDecimal quantity, UnitOfMeasure from, UnitOfMeasure to) {
        return from.convertTo(quantity, to).setScale(SCALE, RoundingMode.HALF_UP);
    }
}
