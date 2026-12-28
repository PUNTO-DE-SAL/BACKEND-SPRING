package team.upao.dev.orders.service.impl;

import java.time.LocalDate;
import team.upao.dev.common.utils.BusinessTime;
import team.upao.dev.users.model.UserModel;
import team.upao.dev.employees.model.EmployeeModel;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.Authentication;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import team.upao.dev.common.dto.PaginationRequestDto;
import team.upao.dev.common.dto.PaginationResponseDto;
import team.upao.dev.common.utils.AfterCommit;
import team.upao.dev.common.utils.PaginationUtils;
import team.upao.dev.employees.service.EmployeeService;
import team.upao.dev.exceptions.ResourceNotFoundException;
import team.upao.dev.inventory.service.ProductInventoryService;
import team.upao.dev.inventory.service.StockLedger;
import team.upao.dev.menu.service.MenuDiarioService;
import team.upao.dev.orders.dto.ChangeOrderStatusDto;
import team.upao.dev.orders.dto.OrderRequestDto;
import team.upao.dev.orders.dto.OrderResponseDto;
import team.upao.dev.orders.dto.ServeProductOrderRequestDto;
import team.upao.dev.orders.enums.OrderStatus;
import team.upao.dev.orders.mapper.OrderMapper;
import team.upao.dev.orders.model.OrderEmployeeModel;
import team.upao.dev.orders.model.OrderModel;
import team.upao.dev.orders.repository.IOrderRepository;
import team.upao.dev.orders.service.OrderService;
import team.upao.dev.orders.utils.OrderPricing;
import team.upao.dev.products.dto.ProductOrderRequestDto;
import team.upao.dev.products.model.ProductModel;
import team.upao.dev.products.model.ProductOrderModel;
import team.upao.dev.products.service.ProductService;
import team.upao.dev.separaciones.model.SeparacionModel;
import team.upao.dev.tables.enums.TableStatus;
import team.upao.dev.tables.model.TableModel;
import team.upao.dev.tables.service.TableService;
import team.upao.dev.websocket.dto.WsOrderEvent;
import team.upao.dev.websocket.dto.WsTableEvent;
import org.springframework.messaging.simp.SimpMessagingTemplate;

@Service
@RequiredArgsConstructor
@Slf4j
public class OrderServiceImpl implements OrderService {
    private final IOrderRepository orderRepository;
    private final OrderMapper orderMapper;
    private final TableService tableService;
    private final ProductService productService;
    private final EmployeeService employeeService;

    private final ProductInventoryService productInventoryService;
    private final StockLedger stockLedger;
    private final MenuDiarioService menuDiarioService;
    private final SimpMessagingTemplate messagingTemplate;

    private static final int COMMENT_LENGTH = 200;

    private double calculateOrderPrice(List<ProductOrderModel> productOrders) {
        return OrderPricing.total(productOrders).doubleValue();
    }

    /**
     * Valida que haya stock suficiente para todos los productos de una orden.
     * Se llama ANTES de crear la orden para evitar pedidos que no se puedan completar.
     */
    private void validateStockForOrder(List<ProductOrderRequestDto> productOrders) {
        log.info("Validando stock para {} productos en la orden", productOrders.size());
        
        // Agregar cantidades por producto (en caso de duplicados)
        Map<Long, Integer> productQuantities = new HashMap<>();
        for (ProductOrderRequestDto po : productOrders) {
            productQuantities.merge(po.getProductId(), po.getQuantity(), Integer::sum);
        }
        
        // Validar cada producto y recolectar errores
        StringBuilder allErrors = new StringBuilder();
        
        for (Map.Entry<Long, Integer> entry : productQuantities.entrySet()) {
            Long productId = entry.getKey();
            Integer quantity = entry.getValue();
            
            ProductModel product = productService.findModelById(productId);
            requireOnSale(product);
            
            // Obtener detalle del error de stock
            String stockError = productInventoryService.getStockErrorDetail(productId, BigDecimal.valueOf(quantity));
            
            if (stockError != null) {
                log.error("Stock insuficiente para producto: {} (ID: {}), cantidad solicitada: {}", 
                    product.getName(), productId, quantity);
                
                if (allErrors.length() > 0) {
                    allErrors.append(" | ");
                }
                allErrors.append(String.format("%s (%d unidades): %s", 
                    product.getName(), quantity, stockError));
            }
        }
        
        if (allErrors.length() > 0) {
            throw new IllegalArgumentException(
                "Stock insuficiente para completar el pedido. " + allErrors.toString()
            );
        }
        
        log.info("Validación de stock completada exitosamente");
    }

    /** Solo lo que se agrega: lo ya pedido tiene sus porciones, del día en que se abrió el pedido. */
    private void requirePortionsForAdded(OrderModel order, Map<Long, Integer> before, Map<Long, Integer> after) {
        Map<Long, Integer> added = new HashMap<>();
        after.forEach((productId, quantity) -> {
            int difference = quantity - before.getOrDefault(productId, 0);
            if (difference > 0) added.put(productId, difference);
        });
        menuDiarioService.requirePortions(added, order.getCreatedAt().atZone(BusinessTime.ZONE).toLocalDate());
    }

    /** La pantalla puede estar desactualizada y ofrecer un producto que ya se retiró. */
    private static void requireOnSale(ProductModel product) {
        if (!Boolean.TRUE.equals(product.getActive()) || !Boolean.TRUE.equals(product.getAvailable())) {
            throw new IllegalArgumentException(product.getName() + " ya no está disponible: quítalo del pedido");
        }
    }

    @Override
    @Transactional
    public OrderResponseDto create(OrderRequestDto order) {
        TableModel table = order.getTableId() == null ? null : requireFreeTable(order.getTableId());
        String takeawayName = table == null ? requireTakeawayName(order.getCustomerName(), null) : null;

        // Validar stock ANTES de crear la orden
        validateStockForOrder(order.getProductOrders());
        Map<Long, Integer> units = new HashMap<>();
        order.getProductOrders().forEach(line -> units.merge(line.getProductId(), line.getQuantity(), Integer::sum));
        menuDiarioService.requirePortions(units, BusinessTime.today());

        OrderModel orderModel = orderMapper.toModel(order);
        orderModel.setTable(table);
        orderModel.setCustomerName(takeawayName);
        if (orderModel.getComment() == null) orderModel.setComment("");

        List<ProductOrderModel> productOrderModel = order
                .getProductOrders()
                .stream()
                .map(productOrderDto -> {
                    ProductModel product = productService.findModelById(productOrderDto.getProductId());

                    return ProductOrderModel.builder()
                            .quantity(productOrderDto.getQuantity())
                            .unitPrice(product.getPrice())
                            .subtotal(productOrderDto.getQuantity() * product.getPrice())
                            .product(product)
                            .productType(product.getProductType().getName())
                            .build();
                })
                .toList();

        orderModel.setProductOrders(productOrderModel);
        assignEmployees(orderModel, findOrderEmployees(order));

        int totalItems = orderModel
                .getProductOrders()
                .stream()
                .mapToInt(ProductOrderModel::getQuantity)
                .sum();

        orderModel.setOrderStatus(OrderStatus.PENDING);
        orderModel.setTotalItems(totalItems);

        productOrderModel.forEach(productOrder -> productOrder.setOrder(orderModel));

        if (table != null) tableService.changeStatus(table.getId(), TableStatus.OCCUPIED);

        double totalPrice = this.calculateOrderPrice(orderModel.getProductOrders());

        orderModel.setTotalPrice(totalPrice);
        orderModel.setPaid(false);

        // Descontar inventario al crear la orden
        stockLedger.apply(orderModel.getProductOrders().stream()
                .map(line -> new StockLedger.Change(line.getProduct().getId(), line.getStockUses(), 0, line.getQuantity()))
                .toList());

        OrderModel saved = orderRepository.save(orderModel);

        // Notificar en tiempo real
        publishOrderEvent("ORDER_CREATED", saved);
        if (table != null) publishTableEvent(table, TableStatus.OCCUPIED);

        return orderMapper.toDto(saved);
    }

    private TableModel requireFreeTable(Long tableId) {
        TableModel table = tableService.findByIdForUpdate(tableId);
        if (!table.getIsActive()) {
            throw new IllegalStateException("La mesa " + table.getNumber() + " ya no está en uso: elige otra");
        }
        if (orderRepository.existsByTableIdAndOrderStatusIn(table.getId(), OrderStatus.OPEN)) {
            throw new IllegalStateException("La mesa " + table.getNumber()
                    + " ya tiene un pedido abierto: agrega los productos a ese pedido o cóbralo antes");
        }
        return table;
    }

    /** Un solo pedido abierto por nombre: así no se confunden al entregar ni se repite uno reenviado. */
    private String requireTakeawayName(String value, UUID ownId) {
        String name = value == null ? "" : value.strip();
        if (name.isEmpty()) {
            throw new IllegalArgumentException("Elige una mesa o indica a nombre de quién es el pedido para llevar");
        }
        if (orderRepository.findTakeawayIds(name, OrderStatus.OPEN).stream().anyMatch(id -> !id.equals(ownId))) {
            throw new IllegalStateException("Ya hay un pedido para llevar abierto a nombre de " + name
                    + ": agrega los productos a ese pedido o usa otro nombre");
        }
        return name;
    }

    @Override
    @Transactional
    public void createFromSeparacion(SeparacionModel separacion) {
        String notes = separacion.getNotes() == null ? "" : separacion.getNotes();
        OrderModel order = OrderModel.builder()
                .separacion(separacion)
                .customerName(separacion.displayName())
                .comment(notes.length() > COMMENT_LENGTH ? notes.substring(0, COMMENT_LENGTH) : notes)
                .orderStatus(OrderStatus.DELIVERED)
                .build();
        // Los insumos ya los descontó la separación
        separacion.getItems().forEach(item -> order.getProductOrders().add(ProductOrderModel.builder()
                .order(order)
                .product(item.getProduct())
                .productType(item.getProduct().getProductType().getName())
                .quantity(item.getQuantity())
                .servedQuantity(item.getQuantity())
                .unitPrice(item.getUnitPrice())
                .subtotal(item.getQuantity() * item.getUnitPrice())
                .build()));
        order.setTotalItems(order.getProductOrders().stream().mapToInt(ProductOrderModel::getQuantity).sum());
        order.setTotalPrice(calculateOrderPrice(order.getProductOrders()));
        assignEmployees(order, currentEmployee().stream().toList());

        publishOrderEvent("ORDER_STATUS_CHANGED", orderRepository.save(order));
    }

    private static void assignEmployees(OrderModel order, List<EmployeeModel> employees) {
        order.setOrdersEmployee(employees.stream()
                .map(employee -> OrderEmployeeModel.builder().order(order).employee(employee).build())
                .toList());
    }

    private Optional<EmployeeModel> currentEmployee() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        return authentication != null && authentication.getPrincipal() instanceof UserModel user
                ? employeeService.findModelByUserId(user.getId())
                : Optional.empty();
    }

    /** Quien atiende es el usuario de la sesión; la lista recibida solo se usa si no es un empleado. */
    private List<EmployeeModel> findOrderEmployees(OrderRequestDto order) {
        Optional<EmployeeModel> current = currentEmployee();
        if (current.isPresent()) return List.of(current.get());
        return order.getOrderEmployees().stream()
                .map(employee -> employeeService.findModelById(employee.getEmployeeId()))
                .toList();
    }

    /** "Servido" es lo que cocina ya terminó; la entrega a la mesa es el estado DELIVERED. */
    private void serveAll(OrderModel order) {
        for (ProductOrderModel po : order.getProductOrders()) {
            po.setServedQuantity(po.getQuantity());
        }
    }

    @Override
    @Transactional
    public OrderResponseDto serveProductOrder(ServeProductOrderRequestDto serveProductOrderRequestDto) {
        UUID orderId = serveProductOrderRequestDto.getOrderId();
        long productOrderId = serveProductOrderRequestDto.getProductOrderId();
        int quantityServe = serveProductOrderRequestDto.getQuantity();

        if (quantityServe == 0) {
            throw new IllegalArgumentException("Quantity cannot be 0");
        }

        OrderModel order = this.findModelByIdForUpdate(orderId);

        if (order.getOrderStatus() != OrderStatus.PREPARING) {
            throw new IllegalStateException("Solo se marcan platos de un pedido en preparación; este está "
                    + order.getOrderStatus().getLabel());
        }

        ProductOrderModel po = order.getProductOrders()
                .stream()
                .filter(p -> p.getId() != null && p.getId().equals(productOrderId))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("ProductOrder with id " + productOrderId + " not found in order " + orderId));

        int newServedQuantity = getNewServedQuantity(po, quantityServe);

        po.setServedQuantity(newServedQuantity);

        OrderModel saved = orderRepository.save(order);

        // Notificar en tiempo real
        publishOrderEvent("PRODUCT_SERVED", saved);

        return orderMapper.toDto(saved);
    }

    private static int getNewServedQuantity(ProductOrderModel po, int quantityServe) {
        int currentServed = po.getServedQuantity() == null ? 0 : po.getServedQuantity();
        int totalQuantity = po.getQuantity() == null ? 0 : po.getQuantity();
        int newServedQuantity = currentServed + quantityServe;

        if (newServedQuantity < 0) {
            throw new IllegalArgumentException(
                    String.format("Cannot unserve %d items. Only %d items are currently marked as served",
                            Math.abs(quantityServe), currentServed)
            );
        }

        if (newServedQuantity > totalQuantity) {
            int remaining = totalQuantity - currentServed;
            throw new IllegalArgumentException(
                    String.format("Cannot serve %d items. Only %d remaining out of %d total (Already served: %d)",
                            quantityServe, remaining, totalQuantity, currentServed)
            );
        }
        return newServedQuantity;
    }

    @Override
    @Transactional(readOnly = true)
    public PaginationResponseDto<OrderResponseDto> findAll(PaginationRequestDto requestDto, List<OrderStatus> statuses,
                                                           String tableNumber, boolean takeaway, LocalDate from, LocalDate to) {
        final List<OrderStatus> included = statuses == null || statuses.isEmpty() ? List.of(OrderStatus.values()) : statuses;
        return toPage(orderRepository.search(included, tableNumber.trim(), takeaway,
                BusinessTime.filterStart(from), BusinessTime.filterEnd(to), PaginationUtils.getPageable(requestDto)));
    }

    @Override
    @Transactional(readOnly = true)
    public PaginationResponseDto<OrderResponseDto> findAllByArrayStatus(PaginationRequestDto requestDto,
                                                                        List<OrderStatus> ordersStatus) {
        final Pageable pageable = PaginationUtils.getPageable(requestDto);
        final Page<OrderModel> entities = orderRepository.findAllByOrderStatusIn(pageable, ordersStatus);
        final List<OrderResponseDto> orderResponseDtos = orderMapper.toDto(entities.getContent());
        return new PaginationResponseDto<>(
                orderResponseDtos,
                entities.getTotalPages(),
                entities.getTotalElements(),
                entities.getSize(),
                entities.getNumber() + 1,
                entities.isEmpty()
        );
    }

    @Override
    @Transactional(readOnly = true)
    public PaginationResponseDto<OrderResponseDto> findAllByTablesAndStatus(PaginationRequestDto requestDto,
                                                                            List<Long> tableIds,
                                                                            List<OrderStatus> ordersStatus) {
        final Pageable pageable = PaginationUtils.getPageable(requestDto);
        final Page<OrderModel> entities = orderRepository.findAllByTableIdInAndOrderStatusIn(pageable, tableIds, ordersStatus);
        final List<OrderResponseDto> orderResponseDtos = orderMapper.toDto(entities.getContent());
        return new PaginationResponseDto<>(
                orderResponseDtos,
                entities.getTotalPages(),
                entities.getTotalElements(),
                entities.getSize(),
                entities.getNumber() + 1,
                entities.isEmpty()
        );
    }

    @Override
    @Transactional(readOnly = true)
    public PaginationResponseDto<OrderResponseDto> findAllByTableId(PaginationRequestDto requestDto, Long tableId) {
        final Pageable pageable = PaginationUtils.getPageable(requestDto);
        final Page<OrderModel> entities = orderRepository.findAllByTableIdAndOrderStatusNotIn(
                pageable, tableId, List.of(OrderStatus.CANCELLED));
        return toPage(entities);
    }

    @Override
    @Transactional(readOnly = true)
    public PaginationResponseDto<OrderResponseDto> findAllByTableNumber(PaginationRequestDto requestDto, String number) {
        return toPage(orderRepository.findAllByTableNumberAndOrderStatusNotIn(
                PaginationUtils.getPageable(requestDto), number, List.of(OrderStatus.CANCELLED)));
    }

    private PaginationResponseDto<OrderResponseDto> toPage(Page<OrderModel> entities) {
        return new PaginationResponseDto<>(
                orderMapper.toDto(entities.getContent()),
                entities.getTotalPages(),
                entities.getTotalElements(),
                entities.getSize(),
                entities.getNumber() + 1,
                entities.isEmpty()
        );
    }

    @Override
    @Transactional(readOnly = true)
    public OrderResponseDto findById(UUID id) {
        OrderModel order = orderRepository
                .findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found with id: " + id));

        return orderMapper.toDto(order);
    }

    @Override
    @Transactional(readOnly = true)
    public OrderModel findModelById(UUID id) {
        return orderRepository
                .findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found with id: " + id));
    }

    @Override
    @Transactional(readOnly = true)
    public OrderModel findModelByOrderIdInPayment(UUID id) {
        return orderRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found with id: " + id));
    }

    @Override
    @Transactional
    public OrderResponseDto update(UUID id, OrderRequestDto order) {
        OrderModel orderModel = this.findModelByIdForUpdate(id);

        OrderStatus currentStatus = orderModel.getOrderStatus();
        if (!currentStatus.isOpen()) {
            throw new IllegalStateException("No se puede modificar un pedido " + currentStatus.getLabel());
        }
        if (orderModel.getSeparacion() != null) {
            throw new IllegalStateException("Este pedido cobra una separación ya entregada: no se puede modificar");
        }
        if (order.getRevision() != null && !order.getRevision().equals(orderModel.getRevision())) {
            throw new IllegalStateException("Otra persona modificó este pedido mientras lo editabas. "
                    + "Ábrelo de nuevo: revisa cómo quedó y repite tu cambio");
        }

        boolean renamed = orderModel.isTakeaway() && order.getCustomerName() != null
                && !order.getCustomerName().strip().equals(orderModel.getCustomerName());
        if (renamed) orderModel.setCustomerName(requireTakeawayName(order.getCustomerName(), id));

        Map<Long, Integer> previousQuantities = quantitiesByProduct(orderModel);

        // Si un producto viene repetido, se suman sus cantidades
        Map<Long, Integer> newQuantities = new LinkedHashMap<>();
        order.getProductOrders().forEach(po -> newQuantities.merge(po.getProductId(), po.getQuantity(), Integer::sum));

        validateStockForOrderUpdate(previousQuantities, newQuantities);
        requirePortionsForAdded(orderModel, previousQuantities, newQuantities);

        List<ProductOrderModel> existing = orderModel.getProductOrders();
        Set<Long> seen = new HashSet<>();
        List<StockLedger.Change> stockChanges = new ArrayList<>();
        Iterator<ProductOrderModel> it = existing.iterator();
        while (it.hasNext()) {
            ProductOrderModel line = it.next();
            Long productId = line.getProduct().getId();
            // Un pedido antiguo puede tener el producto en varias líneas: se consolida en la primera
            boolean keep = seen.add(productId) && newQuantities.containsKey(productId);
            int newQuantity = keep ? newQuantities.get(productId) : 0;
            int served = line.getServedQuantity() == null ? 0 : line.getServedQuantity();
            if (newQuantity < served) {
                throw new IllegalArgumentException(String.format(
                        "%s: ya se sirvieron %d unidades, no se puede reducir a %d",
                        line.getProduct().getName(), served, newQuantity));
            }
            stockChanges.add(new StockLedger.Change(productId, line.getStockUses(), line.getQuantity(), newQuantity));
            if (!keep) {
                it.remove();
                continue;
            }
            // Conserva el precio al que se pidió originalmente
            line.setQuantity(newQuantity);
            line.setSubtotal(newQuantity * line.getUnitPrice());
        }

        newQuantities.forEach((productId, quantity) -> {
            if (seen.contains(productId)) return;
            ProductModel product = productService.findModelById(productId);
            ProductOrderModel line = ProductOrderModel.builder()
                    .order(orderModel)
                    .product(product)
                    .productType(product.getProductType().getName())
                    .quantity(quantity)
                    .unitPrice(product.getPrice())
                    .subtotal(quantity * product.getPrice())
                    .build();
            stockChanges.add(new StockLedger.Change(productId, line.getStockUses(), 0, quantity));
            existing.add(line);
        });

        int totalItems = existing.stream()
                .mapToInt(p -> p.getQuantity() == null ? 0 : p.getQuantity())
                .sum();
        orderModel.setTotalItems(totalItems);

        double totalPrice = this.calculateOrderPrice(existing);
        orderModel.setTotalPrice(totalPrice);

        String comment = order.getComment() == null ? "" : order.getComment();
        boolean linesChanged = !newQuantities.equals(previousQuantities);
        if (linesChanged) {
            OrderStatus next = statusAfterEdit(orderModel);
            // Si aún se preparaba conserva su turno: lo primero que pidió sigue esperando
            if (next == OrderStatus.PENDING && currentStatus != OrderStatus.PENDING) orderModel.setReturnedToKitchenAt(Instant.now());
            orderModel.setOrderStatus(next);
        }
        if (linesChanged || renamed || !comment.equals(orderModel.getComment())) orderModel.setRevision(orderModel.getRevision() + 1);
        orderModel.setComment(comment);

        // Ajustar inventario según las diferencias
        stockLedger.apply(stockChanges);

        OrderModel saved = orderRepository.save(orderModel);

        // Notificar en tiempo real
        publishOrderEvent("ORDER_UPDATED", saved);

        return orderMapper.toDto(saved);
    }

    /**
     * Valida que haya stock suficiente para los incrementos en la orden.
     * Solo valida productos nuevos o con cantidad aumentada.
     */
    private void validateStockForOrderUpdate(Map<Long, Integer> previousQuantities, 
                                              Map<Long, Integer> newQuantities) {
        log.info("Validando stock para actualización de orden");
        
        StringBuilder allErrors = new StringBuilder();
        
        for (Map.Entry<Long, Integer> entry : newQuantities.entrySet()) {
            Long productId = entry.getKey();
            int newQty = entry.getValue();
            int prevQty = previousQuantities.getOrDefault(productId, 0);
            int difference = newQty - prevQty;
            
            // Solo validar si hay incremento
            if (difference > 0) {
                ProductModel product = productService.findModelById(productId);
                requireOnSale(product);
                
                String stockError = productInventoryService.getStockErrorDetail(productId, BigDecimal.valueOf(difference));
                
                if (stockError != null) {
                    log.error("Stock insuficiente para incremento de producto: {} (ID: {}), " +
                        "cantidad adicional solicitada: {}", product.getName(), productId, difference);
                    
                    if (allErrors.length() > 0) {
                        allErrors.append(" | ");
                    }
                    allErrors.append(String.format("%s (+%d): %s", 
                        product.getName(), difference, stockError));
                }
            }
        }
        
        if (allErrors.length() > 0) {
            throw new IllegalArgumentException(
                "Stock insuficiente para modificar el pedido. " + allErrors.toString()
            );
        }
        
        log.info("Validación de stock para actualización completada");
    }

    private static Map<Long, Integer> quantitiesByProduct(OrderModel order) {
        Map<Long, Integer> quantities = new HashMap<>();
        for (ProductOrderModel line : order.getProductOrders()) {
            quantities.merge(line.getProduct().getId(), line.getQuantity(), Integer::sum);
        }
        return quantities;
    }

    /** Si queda algo por cocinar el pedido vuelve a cocina; si se quitó lo que faltaba, ya está listo. */
    private static OrderStatus statusAfterEdit(OrderModel order) {
        OrderStatus current = order.getOrderStatus();
        boolean pendingUnits = order.getProductOrders().stream().anyMatch(line -> unservedUnits(line) > 0);
        return switch (current) {
            case READY, DELIVERED -> pendingUnits ? OrderStatus.PENDING : current;
            case PENDING, PREPARING -> pendingUnits ? current : OrderStatus.READY;
            case PAID, CANCELLED -> current;
        };
    }

    private static int unservedUnits(ProductOrderModel line) {
        return line.getQuantity() - (line.getServedQuantity() == null ? 0 : line.getServedQuantity());
    }

    private static final Set<String> KITCHEN = Set.of("COCINERO", "GERENTE", "ADMINISTRADOR");
    private static final Set<String> FLOOR = Set.of("MESERO", "CAJERO", "GERENTE", "ADMINISTRADOR");
    private static final Set<String> CASHIER = Set.of("CAJERO", "GERENTE", "ADMINISTRADOR");

    @Override
    @Transactional
    public OrderResponseDto changeStatus(ChangeOrderStatusDto request) {
        OrderModel order = this.findModelByIdForUpdate(request.getOrderId());
        OrderStatus next = request.getStatus();

        requireRoleFor(next);
        if (order.getOrderStatus() == next) return orderMapper.toDto(order);
        validateTransition(order, next);

        if (next == OrderStatus.CANCELLED) {
            cancel(order, request.getReason());
        } else if (next == OrderStatus.READY) {
            serveAll(order);
        }

        order.setOrderStatus(next);
        OrderModel saved = orderRepository.save(order);
        publishOrderEvent("ORDER_STATUS_CHANGED", saved);

        return orderMapper.toDto(saved);
    }

    /** Cocina prepara, el salón entrega y solo la caja o la gerencia cancelan. */
    private static void requireRoleFor(OrderStatus next) {
        Set<String> allowed = switch (next) {
            case PENDING, PREPARING, READY -> KITCHEN;
            case DELIVERED -> FLOOR;
            case CANCELLED, PAID -> CASHIER;
        };
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        boolean hasRole = authentication != null && authentication.getAuthorities().stream()
                .anyMatch(authority -> allowed.contains(authority.getAuthority().replaceFirst("^ROLE_", "")));
        if (!hasRole) {
            throw new AccessDeniedException("Tu rol no puede dejar un pedido " + next.getLabel());
        }
    }

    /** Los estados avanzan de uno en uno. */
    private static void validateTransition(OrderModel order, OrderStatus next) {
        OrderStatus current = order.getOrderStatus();
        boolean allowed = switch (next) {
            case PREPARING -> current == OrderStatus.PENDING;
            case READY -> current == OrderStatus.PREPARING;
            case DELIVERED -> current == OrderStatus.READY;
            case CANCELLED -> current.isOpen();
            // Pagado solo se llega registrando el cobro: así toda venta queda en Pagos y en la caja
            case PAID -> throw new IllegalStateException("Registra el cobro para marcar el pedido como pagado");
            // A pendiente solo se vuelve agregando productos
            case PENDING -> false;
        };
        if (!allowed) {
            throw new IllegalStateException("Un pedido " + current.getLabel() + " no puede pasar a " + next.getLabel());
        }
    }

    private void cancel(OrderModel order, String reason) {
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("Indica el motivo de la cancelación");
        }
        order.setCancelReason(reason.strip());
        order.setCancelledBy(SecurityContextHolder.getContext().getAuthentication().getName());
        order.setCancelledAt(Instant.now());
        log.info("Pedido {} cancelado por {} estando {}", order.getId(), order.getCancelledBy(),
                order.getOrderStatus().getLabel());

        // La mesa se bloquea antes que el inventario, igual que al crear un pedido
        releaseTable(order);
        restoreUncookedStock(order);
    }

    /** Devuelve los insumos de lo que cocina no empezó; lo ya cocinado se gastó. */
    private void restoreUncookedStock(OrderModel order) {
        if (order.getOrderStatus() != OrderStatus.PENDING) return;

        stockLedger.apply(order.getProductOrders().stream()
                .map(line -> new StockLedger.Change(line.getProduct().getId(), line.getStockUses(),
                        line.getQuantity(), line.getQuantity() - unservedUnits(line)))
                .toList());
    }

    @Override
    @Transactional
    public void markAsPaid(OrderModel order) {
        if (Boolean.TRUE.equals(order.getPaid())) return;

        order.setPaid(true);
        order.setPaidAt(Instant.now());
        order.setOrderStatus(OrderStatus.PAID);
        OrderModel saved = orderRepository.save(order);

        publishOrderEvent("ORDER_STATUS_CHANGED", saved);
        releaseTable(saved);
    }

    @Override
    @Transactional
    public void revertPayment(OrderModel order) {
        if (order.getTable() != null) {
            TableModel table = tableService.findByIdForUpdate(order.getTable().getId());
            if (!table.getIsActive()) {
                throw new IllegalStateException("La mesa " + table.getNumber() + " ya no está en uso: no se puede reabrir su pedido");
            }
            if (orderRepository.existsByTableIdAndIdNotAndOrderStatusIn(table.getId(), order.getId(), OrderStatus.OPEN)) {
                throw new IllegalStateException("La mesa " + table.getNumber()
                        + " ya atiende otro pedido: ciérralo antes de eliminar este pago");
            }
        }
        if (order.isTakeaway() && order.getCustomerName() != null) requireTakeawayName(order.getCustomerName(), order.getId());
        order.setPaid(false);
        order.setPaidAt(null);
        order.setOrderStatus(OrderStatus.DELIVERED);
        OrderModel saved = orderRepository.save(order);
        publishOrderEvent("ORDER_STATUS_CHANGED", saved);

        if (saved.getTable() == null) return;
        tableService.changeStatus(saved.getTable().getId(), TableStatus.OCCUPIED);
        publishTableEvent(saved.getTable(), TableStatus.OCCUPIED);
    }

    /** Libera la mesa salvo que la ocupe otro pedido abierto. */
    private void releaseTable(OrderModel order) {
        if (order.getTable() == null) return;
        Long tableId = order.getTable().getId();
        tableService.findByIdForUpdate(tableId);
        if (orderRepository.existsByTableIdAndIdNotAndOrderStatusIn(tableId, order.getId(), OrderStatus.OPEN)) return;

        tableService.changeStatus(tableId, TableStatus.AVAILABLE);
        publishTableEvent(order.getTable(), TableStatus.AVAILABLE);
    }

    @Override
    @Transactional
    public OrderModel findModelByIdForUpdate(UUID id) {
        return orderRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found with id: " + id));
    }

    @Override
    @Transactional
    public String delete(UUID id) {
        OrderModel order = this.findModelByIdForUpdate(id);
        if (Boolean.TRUE.equals(order.getPaid())) {
            throw new IllegalStateException("No se puede eliminar un pedido pagado");
        }
        if (order.getOrderStatus().isOpen()) {
            releaseTable(order);
            restoreUncookedStock(order);
        }
        orderRepository.delete(order);
        return "Deleted order with id: " + id;
    }

    // ── WebSocket helpers ─────────────────────────────────────────

    private void publishOrderEvent(String type, OrderModel order) {
        try {
            WsOrderEvent event = WsOrderEvent.builder()
                    .type(type)
                    .orderId(order.getId() != null ? order.getId().toString() : null)
                    .tableId(order.getTable() != null ? order.getTable().getId().intValue() : null)
                    .tableNumber(order.getTable() != null ? order.getTable().getNumber() : null)
                    .customerName(order.getCustomerName())
                    .separacionId(order.getSeparacion() != null ? order.getSeparacion().getId() : null)
                    .orderStatus(order.getOrderStatus() != null ? order.getOrderStatus().name() : null)
                    .build();
            // Tras el commit: quien reciba el aviso ya puede leer los datos nuevos
            AfterCommit.run(() -> messagingTemplate.convertAndSend("/topic/orders", event));
            log.debug("WS published {} for order {}", type, event.getOrderId());
        } catch (Exception e) {
            log.warn("No se pudo publicar evento WS {}: {}", type, e.getMessage());
        }
    }

    private void publishTableEvent(TableModel table, TableStatus status) {
        try {
            WsTableEvent event = WsTableEvent.builder()
                    .type("TABLE_STATUS_CHANGED")
                    .tableId(table.getId())
                    .tableNumber(table.getNumber())
                    .tableStatus(status.name())
                    .build();
            // Tras el commit: quien reciba el aviso ya puede leer los datos nuevos
            AfterCommit.run(() -> messagingTemplate.convertAndSend("/topic/tables", event));
            log.debug("WS published {} for table {}", status, table.getId());
        } catch (Exception e) {
            log.warn("No se pudo publicar el estado de la mesa: {}", e.getMessage());
        }
    }
}
