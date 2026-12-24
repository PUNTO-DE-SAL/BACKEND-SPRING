package team.upao.dev.orders.enums;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

import java.util.List;

/** PENDING → PREPARING → READY → DELIVERED → PAID; CANCELLED desde cualquiera sin pagar. */
@Getter
@RequiredArgsConstructor
public enum OrderStatus {
    PENDING("pendiente"),
    PREPARING("en preparación"),
    READY("listo"),
    DELIVERED("entregado"),
    PAID("pagado"),
    CANCELLED("cancelado");

    /** Mientras el pedido está en uno de estos, ocupa su mesa. */
    public static final List<OrderStatus> OPEN = List.of(PENDING, PREPARING, READY, DELIVERED);

    private final String label;

    public boolean isOpen() {
        return OPEN.contains(this);
    }
}
