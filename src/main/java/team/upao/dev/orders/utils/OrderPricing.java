package team.upao.dev.orders.utils;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import team.upao.dev.products.enums.ProductTypeEnum;
import team.upao.dev.products.model.ProductOrderModel;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.IntStream;

/** Qué se cobra de un pedido: cada segundo incluye una entrada y, si sobran, se cobran las más caras. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public class OrderPricing {
    public record ChargedLine(ProductOrderModel line, int quantity, BigDecimal unitPrice) {
        public BigDecimal total() {
            return unitPrice.multiply(BigDecimal.valueOf(quantity));
        }
    }

    public static BigDecimal total(List<ProductOrderModel> lines) {
        return chargedLines(lines).stream().map(ChargedLine::total).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    /** Solo las líneas con unidades cobradas, en el orden del pedido. */
    public static List<ChargedLine> chargedLines(List<ProductOrderModel> productOrders) {
        if (productOrders == null) return List.of();
        List<ProductOrderModel> lines = productOrders.stream().filter(java.util.Objects::nonNull).toList();

        int excess = Math.max(0, units(lines, ProductTypeEnum.ENTRADAS) - units(lines, ProductTypeEnum.SEGUNDOS));
        int[] charged = lines.stream().mapToInt(line -> isType(line, ProductTypeEnum.ENTRADAS) ? 0 : quantity(line)).toArray();

        List<Integer> starters = new ArrayList<>(IntStream.range(0, lines.size())
                .filter(i -> isType(lines.get(i), ProductTypeEnum.ENTRADAS)).boxed().toList());
        starters.sort(Comparator.comparing((Integer i) -> unitPrice(lines.get(i))).reversed());
        for (int i : starters) {
            charged[i] = Math.min(quantity(lines.get(i)), excess);
            excess -= charged[i];
        }

        return IntStream.range(0, lines.size())
                .filter(i -> charged[i] > 0)
                .mapToObj(i -> new ChargedLine(lines.get(i), charged[i], unitPrice(lines.get(i))))
                .toList();
    }

    private static int units(List<ProductOrderModel> lines, ProductTypeEnum type) {
        return lines.stream().filter(line -> isType(line, type)).mapToInt(OrderPricing::quantity).sum();
    }

    private static int quantity(ProductOrderModel line) {
        return line.getQuantity() == null ? 0 : line.getQuantity();
    }

    private static boolean isType(ProductOrderModel line, ProductTypeEnum type) {
        return line.getProduct() != null && line.getProduct().getProductType() != null
                && type.name().equalsIgnoreCase(line.getProduct().getProductType().getName());
    }

    /** El precio con que se pidió; el actual del producto solo si la línea no lo guardó. */
    private static BigDecimal unitPrice(ProductOrderModel line) {
        if (line.getUnitPrice() != null) return BigDecimal.valueOf(line.getUnitPrice());
        return line.getProduct() != null && line.getProduct().getPrice() != null
                ? BigDecimal.valueOf(line.getProduct().getPrice())
                : BigDecimal.ZERO;
    }
}
