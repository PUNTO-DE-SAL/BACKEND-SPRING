package team.upao.dev.separaciones.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import team.upao.dev.common.utils.AfterCommit;
import team.upao.dev.common.utils.BusinessTime;
import team.upao.dev.customers.service.CustomerService;
import team.upao.dev.exceptions.ResourceNotFoundException;
import team.upao.dev.inventory.service.StockLedger;
import team.upao.dev.menu.service.MenuDiarioService;
import team.upao.dev.orders.repository.IOrderRepository;
import team.upao.dev.orders.service.OrderService;
import team.upao.dev.orders.utils.OrderPricing;
import team.upao.dev.pensionistas.model.PensionistaModel;
import team.upao.dev.pensionistas.service.PensionistaService;
import team.upao.dev.products.enums.ProductTypeEnum;
import team.upao.dev.products.model.ProductModel;
import team.upao.dev.products.model.ProductOrderModel;
import team.upao.dev.products.service.ProductService;
import team.upao.dev.separaciones.dto.*;
import team.upao.dev.separaciones.enums.SeparacionStatus;
import team.upao.dev.separaciones.mapper.SeparacionMapper;
import team.upao.dev.separaciones.model.SeparacionItemModel;
import team.upao.dev.separaciones.model.SeparacionModel;
import team.upao.dev.separaciones.repository.ISeparacionRepository;
import team.upao.dev.separaciones.service.SeparacionService;
import team.upao.dev.websocket.dto.WsSeparacionEvent;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class SeparacionServiceImpl implements SeparacionService {

    private final ISeparacionRepository separacionRepository;
    private final IOrderRepository orderRepository;
    private final MenuDiarioService menuDiarioService;
    private final PensionistaService pensionistaService;
    private final CustomerService customerService;
    private final ProductService productService;
    private final OrderService orderService;
    private final StockLedger stockLedger;
    private final SeparacionMapper mapper;
    private final SimpMessagingTemplate messagingTemplate;

    // ── Precio ───────────────────────────────────────────────────────

    /** El mismo cálculo que un pedido: las entradas incluidas con un segundo no se cobran. */
    private static double calculateRegularPrice(List<SeparacionItemModel> items) {
        return OrderPricing.total(items.stream().map(item -> ProductOrderModel.builder()
                .product(item.getProduct())
                .quantity(item.getQuantity())
                .unitPrice(item.getUnitPrice())
                .build()).toList()).doubleValue();
    }

    /** Un crédito por menú: cada segundo o plato a la carta es uno, y toda separación usa al menos uno. */
    private static int countMenus(List<SeparacionItemModel> items) {
        int menus = items.stream()
                .filter(item -> isType(item.getProduct(), ProductTypeEnum.SEGUNDOS) || isType(item.getProduct(), ProductTypeEnum.CARTA))
                .mapToInt(SeparacionItemModel::getQuantity).sum();
        return Math.max(1, menus);
    }

    private static boolean isType(ProductModel product, ProductTypeEnum type) {
        return product.getProductType() != null && type.name().equalsIgnoreCase(product.getProductType().getName());
    }

    // ── Creación ─────────────────────────────────────────────────────

    @Override
    @Transactional
    public SeparacionResponseDto create(SeparacionRequestDto dto) {
        LocalDate today = BusinessTime.today();
        SeparacionModel separacion = SeparacionModel.builder().date(today).notes(dto.getNotes()).build();
        boolean isPensionista = dto.getPensionistaId() != null;

        List<SeparacionItemModel> items = buildItems(dto.getItems(), separacion, isPensionista);
        separacion.setItems(items);

        if (isPensionista) {
            separacion.setCredits(countMenus(items));
            // Queda bloqueado: dos separaciones a la vez no comprometen los mismos créditos
            PensionistaModel pensionista = pensionistaService.requireCredits(dto.getPensionistaId(), separacion.getCredits());
            separacion.setPensionista(pensionista);
            separacion.setTotalPrice(separacion.getCredits() * pensionista.getPlanPricePerMeal());
        } else {
            separacion.setTotalPrice(calculateRegularPrice(items));
        }
        if (dto.getCustomerId() != null) {
            separacion.setCustomer(customerService.findModelById(dto.getCustomerId()));
        } else {
            separacion.setClientName(dto.getClientName());
        }

        Map<Long, Integer> units = new TreeMap<>();
        items.forEach(item -> units.merge(item.getProduct().getId(), item.getQuantity(), Integer::sum));
        menuDiarioService.requirePortions(units, today);

        reserveStock(separacion);
        SeparacionModel saved = separacionRepository.save(separacion);
        log.info("Separación creada id={}", saved.getId());
        return changed(saved);
    }

    private List<SeparacionItemModel> buildItems(List<SeparacionItemRequestDto> dtos, SeparacionModel separacion, boolean isPensionista) {
        List<SeparacionItemModel> items = new ArrayList<>();
        for (SeparacionItemRequestDto dto : dtos) {
            ProductModel product = productService.findModelById(dto.getProductId());
            if (!Boolean.TRUE.equals(product.getAvailable()) || !Boolean.TRUE.equals(product.getActive())) {
                throw new IllegalArgumentException("El producto '" + product.getName() + "' no está disponible hoy");
            }
            items.add(SeparacionItemModel.builder()
                    .separacion(separacion)
                    .product(product)
                    .quantity(dto.getQuantity())
                    .unitPrice(isPensionista ? 0.0 : product.getPrice())
                    .build());
        }
        return items;
    }

    // ── Consultas ────────────────────────────────────────────────────

    @Override
    @Transactional(readOnly = true)
    public SeparacionResponseDto findById(Long id) {
        return toDto(separacionRepository.findById(id).orElseThrow(() -> notFound(id)));
    }

    @Override
    @Transactional(readOnly = true)
    public List<SeparacionResponseDto> findByDate(LocalDate date) {
        return toDto(separacionRepository.findAllByDateOrderByCreatedAtAsc(date));
    }

    @Override
    @Transactional(readOnly = true)
    public List<SeparacionResponseDto> findToday() {
        return toDto(separacionRepository.findByDateAndUnfinishedBefore(BusinessTime.today()));
    }

    // ── Cambio de estado ─────────────────────────────────────────────

    @Override
    @Transactional
    public SeparacionResponseDto changeStatus(Long id, SeparacionStatusUpdateDto dto) {
        SeparacionModel separacion = separacionRepository.findByIdForUpdate(id).orElseThrow(() -> notFound(id));
        SeparacionStatus current = separacion.getStatus();
        SeparacionStatus next = dto.getStatus();
        validateTransition(current, next);

        separacion.setStatus(next);
        if (next == SeparacionStatus.ENTREGADA) {
            deliver(separacion);
        } else if (next == SeparacionStatus.CANCELADA && current == SeparacionStatus.PENDIENTE && separacion.getStockDeducted()) {
            // Lista ya está cocinada: sus insumos se gastaron
            stockLedger.apply(separacion.getItems().stream().map(item -> stockChange(item, item.getQuantity(), 0)).toList());
        }

        SeparacionModel saved = separacionRepository.save(separacion);
        log.info("Separación {} cambió de {} a {}", id, current, next);
        return changed(saved);
    }

    @Override
    @Transactional
    public String cancel(Long id) {
        SeparacionStatusUpdateDto dto = new SeparacionStatusUpdateDto();
        dto.setStatus(SeparacionStatus.CANCELADA);
        changeStatus(id, dto);
        return "Separación " + id + " cancelada";
    }

    /** El pensionista ya pagó su plan y usa sus créditos; a los demás se les cobra desde ahora, como un pedido entregado. */
    private void deliver(SeparacionModel separacion) {
        if (!separacion.getStockDeducted()) reserveStock(separacion);
        if (separacion.getPensionista() != null) {
            pensionistaService.registrarConsumo(separacion.getPensionista(), separacion);
        } else {
            orderService.createFromSeparacion(separacion);
        }
    }

    private void reserveStock(SeparacionModel separacion) {
        stockLedger.apply(separacion.getItems().stream().map(item -> stockChange(item, 0, item.getQuantity())).toList());
        separacion.setStockDeducted(true);
    }

    private static StockLedger.Change stockChange(SeparacionItemModel item, int before, int after) {
        return new StockLedger.Change(item.getProduct().getId(), item.getStockUses(), before, after);
    }

    // ── Apoyo ────────────────────────────────────────────────────────

    private static ResourceNotFoundException notFound(Long id) {
        return new ResourceNotFoundException("Separación no encontrada con id: " + id);
    }

    private static void validateTransition(SeparacionStatus current, SeparacionStatus next) {
        if (current == SeparacionStatus.ENTREGADA || current == SeparacionStatus.CANCELADA) {
            throw new IllegalStateException("La separación ya está " + current.name().toLowerCase());
        }
        if (next == SeparacionStatus.PENDIENTE) {
            throw new IllegalStateException("Una separación no puede volver a estar pendiente");
        }
    }

    private SeparacionResponseDto changed(SeparacionModel separacion) {
        WsSeparacionEvent event = new WsSeparacionEvent(separacion.getId(), separacion.getStatus().name());
        AfterCommit.run(() -> {
            try {
                messagingTemplate.convertAndSend("/topic/separaciones", event);
            } catch (Exception e) {
                log.warn("No se pudo avisar el cambio de la separación {}: {}", event.separacionId(), e.getMessage());
            }
        });
        return toDto(separacion);
    }

    private SeparacionResponseDto toDto(SeparacionModel separacion) {
        return toDto(List.of(separacion)).getFirst();
    }

    private List<SeparacionResponseDto> toDto(List<SeparacionModel> separaciones) {
        if (separaciones.isEmpty()) return List.of();
        Map<Long, SeparacionOrderDto> orders = orderRepository
                .findBySeparacionIds(separaciones.stream().map(SeparacionModel::getId).toList()).stream()
                .collect(Collectors.toMap(SeparacionOrderDto::separacionId, Function.identity()));
        return separaciones.stream().map(separacion -> mapper.toDto(separacion, orders.get(separacion.getId()))).toList();
    }
}
