package team.upao.dev.separaciones.dto;

import lombok.Builder;
import lombok.Getter;
import lombok.Setter;
import team.upao.dev.orders.enums.OrderStatus;
import team.upao.dev.separaciones.enums.SeparacionStatus;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@Getter @Setter
@Builder
public class SeparacionResponseDto {
    private Long id;
    private LocalDate date;
    private Long pensionistaId;
    private String pensionistaName;
    private Long customerId;
    private String clientName;
    private SeparacionStatus status;
    private Double totalPrice;
    /** Créditos del pensionista que usa; 0 si paga el cliente. */
    private Integer credits;
    /** Pedido con el que se cobra, desde que se entrega. */
    private UUID orderId;
    private OrderStatus orderStatus;
    private String notes;
    private Instant createdAt;
    private List<SeparacionItemResponseDto> items;
}
