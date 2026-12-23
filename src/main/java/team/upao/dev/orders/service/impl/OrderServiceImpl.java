package team.upao.dev.orders.service.impl;

import team.upao.dev.users.model.UserModel;
import team.upao.dev.employees.model.EmployeeModel;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.Authentication;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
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
import team.upao.dev.inventory.dto.ProductInventoryResponseDto;
import team.upao.dev.inventory.service.InventoryService;
import team.upao.dev.inventory.service.ProductInventoryService;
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
import team.upao.dev.products.dto.ProductOrderRequestDto;
import team.upao.dev.products.enums.ProductTypeEnum;
import team.upao.dev.products.model.ProductModel;
import team.upao.dev.products.model.ProductOrderModel;
import team.upao.dev.products.service.ProductService;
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
    private final InventoryService inventoryService;
    private final SimpMessagingTemplate messagingTemplate;

    private BigDecimal resolveUnitPrice(ProductOrderModel productOrderModel) {
        if (productOrderModel == null) return BigDecimal.ZERO;

        if (productOrderModel.getUnitPrice() != null) {
            return BigDecimal.valueOf(productOrderModel.getUnitPrice());
        }

        if (productOrderModel.getProduct() != null && productOrderModel.getProduct().getPrice() != null) {
            Double price = productOrderModel.getProduct().getPrice();
            return BigDecimal.valueOf(price);
        }

        return BigDecimal.ZERO;
    }

    private double calculateOrderPrice(List<ProductOrderModel> productOrders) {
        if (productOrders == null || productOrders.isEmpty()) return 0.0;

        BigDecimal total = BigDecimal.ZERO;
        List<BigDecimal> startersPrices = new ArrayList<>();
        int segundosUnits = 0;

        for (ProductOrderModel productOrderModel : productOrders) {
            if (productOrderModel == null) continue;

            final int qty = productOrderModel.getQuantity() == null ? 0 : productOrderModel.getQuantity();
            final BigDecimal price = resolveUnitPrice(productOrderModel);
            final String typeName = productOrderModel.getProduct() != null && productOrderModel.getProduct().getProductType() != null
                    ? Optional.ofNullable(productOrderModel.getProduct().getProductType().getName()).orElse("")
                    : "";

            if (ProductTypeEnum.SEGUNDOS.name().equalsIgnoreCase(typeName)) {
                segundosUnits += qty;
                total = total.add(price.multiply(BigDecimal.valueOf(qty)));
            } else if (ProductTypeEnum.ENTRADAS.name().equalsIgnoreCase(typeName)) {
                startersPrices.addAll(Collections.nCopies(qty, price));
            } else {
                total = total.add(price.multiply(BigDecimal.valueOf(qty)));
            }
        }

        startersPrices.sort(Comparator.reverseOrder());
        final int startersToCollect = Math.max(0, startersPrices.size() - segundosUnits);
        for (int i = 0; i < startersToCollect; i++) {
            total = total.add(startersPrices.get(i));
        }

        return total.doubleValue();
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

    @Override
    @Transactional
    public OrderResponseDto create(OrderRequestDto order) {
        // Validar stock ANTES de crear la orden
        validateStockForOrder(order.getProductOrders());
        
        OrderModel orderModel = orderMapper.toModel(order);

        if (order.getTableId() != null) {
            TableModel table = tableService.findById(order.getTableId());
            orderModel.setTable(table);
        }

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
                            .build();
                })
                .toList();

        List<OrderEmployeeModel> orderEmployeeModel = findOrderEmployees(order)
                .stream()
                .map(employee -> OrderEmployeeModel.builder()
                        .employee(employee)
                        .minutesSpent(0)
                        .build())
                .toList();

        orderModel.setProductOrders(productOrderModel);
        orderModel.setOrdersEmployee(orderEmployeeModel);

        int totalItems = orderModel
                .getProductOrders()
                .stream()
                .mapToInt(ProductOrderModel::getQuantity)
                .sum();

        orderModel.setOrderStatus(OrderStatus.PENDING);
        orderModel.setTotalItems(totalItems);

        productOrderModel.forEach(productOrder -> productOrder.setOrder(orderModel));

        orderEmployeeModel.forEach(orderEmployee -> orderEmployee.setOrder(orderModel));

        TableModel table = tableService.findById(orderModel.getTable().getId());

        this.tableService.changeStatus(table.getId(), TableStatus.OCCUPIED);

        double totalPrice = this.calculateOrderPrice(orderModel.getProductOrders());

        orderModel.setTotalPrice(totalPrice);
        orderModel.setPaid(false);

        OrderModel saved = orderRepository.save(orderModel);

        // Descontar inventario al crear la orden
        moveInventory(quantitiesByProduct(saved), Map.of());

        // Notificar en tiempo real
        publishOrderEvent("ORDER_CREATED", saved);
        publishTableEvent("TABLE_STATUS_CHANGED", saved.getTable().getId(), TableStatus.OCCUPIED.name());

        return orderMapper.toDto(saved);
    }

    /** Quien atiende es el usuario de la sesión; la lista recibida solo se usa si no es un empleado. */
    private List<EmployeeModel> findOrderEmployees(OrderRequestDto order) {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof UserModel user) {
            Optional<EmployeeModel> current = employeeService.findModelByUserId(user.getId());
            if (current.isPresent()) return List.of(current.get());
        }
        return order.getOrderEmployees().stream()
                .map(employee -> employeeService.findModelById(employee.getEmployeeId()))
                .toList();
    }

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

        if (order.getOrderStatus() == OrderStatus.COMPLETED || order.getOrderStatus() == OrderStatus.CANCELLED) {
            throw new IllegalArgumentException("Cannot modify items for a " + order.getOrderStatus() + " order");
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
    public PaginationResponseDto<OrderResponseDto> findAll(PaginationRequestDto requestDto, OrderStatus status) {
        final Pageable pageable = PaginationUtils.getPageable(requestDto);
        final Page<OrderModel> entities;

        if (status != null) {
            entities = orderRepository.findAllByOrderStatus(pageable, status);
        } else {
            entities = orderRepository.findAll(pageable);
        }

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
                pageable, tableId, List.of(OrderStatus.COMPLETED, OrderStatus.CANCELLED));
        final List<OrderResponseDto> orderDtos = orderMapper.toDto(entities.getContent());
        return new PaginationResponseDto<>(
                orderDtos,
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
    public List<OrderResponseDto> findByTableIds(List<Long> tableIds) {
        List<OrderModel> order = orderRepository
                .findByTableIdIn(tableIds)
                .orElseThrow(() -> new ResourceNotFoundException("No pending orders found for the given table IDs"));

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
        return orderRepository.findByOrderIdInPaymentModel(id)
                .orElseThrow(() -> new ResourceNotFoundException("Order not found with id: " + id));
    }

    @Override
    @Transactional
    public OrderResponseDto update(UUID id, OrderRequestDto order) {
        OrderModel orderModel = this.findModelByIdForUpdate(id);

        // Bloquear modificaciones si el pedido ya está en READY o estados posteriores
        OrderStatus currentStatus = orderModel.getOrderStatus();
        if (currentStatus == OrderStatus.READY || 
            currentStatus == OrderStatus.PAID || 
            currentStatus == OrderStatus.COMPLETED || 
            currentStatus == OrderStatus.CANCELLED) {
            throw new IllegalArgumentException(
                String.format("No se puede modificar un pedido en estado %s. El pedido ya fue preparado o finalizado.", 
                    currentStatus)
            );
        }

        Map<Long, Integer> previousQuantities = quantitiesByProduct(orderModel);

        // Si un producto viene repetido, se suman sus cantidades
        Map<Long, Integer> newQuantities = new LinkedHashMap<>();
        order.getProductOrders().forEach(po -> newQuantities.merge(po.getProductId(), po.getQuantity(), Integer::sum));

        validateStockForOrderUpdate(previousQuantities, newQuantities);

        List<ProductOrderModel> existing = orderModel.getProductOrders();
        Set<Long> seen = new HashSet<>();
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
            existing.add(ProductOrderModel.builder()
                    .order(orderModel)
                    .product(product)
                    .quantity(quantity)
                    .unitPrice(product.getPrice())
                    .subtotal(quantity * product.getPrice())
                    .build());
        });

        int totalItems = existing.stream()
                .mapToInt(p -> p.getQuantity() == null ? 0 : p.getQuantity())
                .sum();
        orderModel.setTotalItems(totalItems);

        double totalPrice = this.calculateOrderPrice(existing);
        orderModel.setTotalPrice(totalPrice);

        orderModel.setComment(order.getComment() == null ? "" : order.getComment());

        OrderModel saved = orderRepository.save(orderModel);

        // Ajustar inventario según las diferencias
        moveInventory(newQuantities, previousQuantities);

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

    private record StockMovement(ProductInventoryResponseDto ingredient, int units) {}

    /**
     * Lleva el inventario de {@code previous} a {@code current} (unidades por producto):
     * descuenta lo que aumenta y devuelve lo que disminuye.
     */
    private void moveInventory(Map<Long, Integer> current, Map<Long, Integer> previous) {
        Set<Long> productIds = new HashSet<>(current.keySet());
        productIds.addAll(previous.keySet());

        List<StockMovement> movements = new ArrayList<>();
        for (Long productId : productIds) {
            int difference = current.getOrDefault(productId, 0) - previous.getOrDefault(productId, 0);
            if (difference == 0) continue;
            productInventoryService.getRecipeByProductId(productId)
                    .forEach(ingredient -> movements.add(new StockMovement(ingredient, difference)));
        }

        // Mismo orden en todos los pedidos para no provocar interbloqueos entre ellos
        movements.sort(Comparator.comparing(movement -> movement.ingredient().getInventoryId()));

        for (StockMovement movement : movements) {
            ProductInventoryResponseDto ingredient = movement.ingredient();
            BigDecimal quantity = ingredient.getQuantity().multiply(BigDecimal.valueOf(Math.abs(movement.units())));
            if (movement.units() > 0) {
                inventoryService.deductStock(ingredient.getInventoryId(), quantity, ingredient.getUnitOfMeasure());
            } else {
                inventoryService.restoreStock(ingredient.getInventoryId(), quantity, ingredient.getUnitOfMeasure());
            }
        }
    }

    private static final List<OrderStatus> IN_PROGRESS =
            List.of(OrderStatus.PENDING, OrderStatus.PREPARING, OrderStatus.READY);

    @Override
    @Transactional
    public OrderResponseDto changeStatus(ChangeOrderStatusDto changeOrderStatusDto) {
        OrderModel order = this.findModelByIdForUpdate(changeOrderStatusDto.getOrderId());
        OrderStatus current = order.getOrderStatus();
        OrderStatus next = changeOrderStatusDto.getStatus();

        if (current == next) return orderMapper.toDto(order);
        validateTransition(order, next);

        if (next == OrderStatus.PAID) {
            markAsPaid(order);
            return orderMapper.toDto(order);
        }

        if (next == OrderStatus.READY) {
            serveAll(order);
        } else if (next == OrderStatus.CANCELLED) {
            moveInventory(Map.of(), quantitiesByProduct(order));
        }

        order.setOrderStatus(next);
        OrderModel saved = orderRepository.save(order);

        publishOrderEvent("ORDER_STATUS_CHANGED", saved);
        if (!IN_PROGRESS.contains(next)) releaseTable(saved);

        return orderMapper.toDto(saved);
    }

    private static void validateTransition(OrderModel order, OrderStatus next) {
        OrderStatus current = order.getOrderStatus();
        boolean paid = Boolean.TRUE.equals(order.getPaid());
        boolean allowed = switch (current) {
            case PENDING, PREPARING, READY -> !paid || next == OrderStatus.COMPLETED;
            // Un pedido entregado todavía puede cobrarse
            case COMPLETED -> next == OrderStatus.PAID && !paid;
            case PAID -> next == OrderStatus.COMPLETED;
            case CANCELLED -> false;
        };
        if (!allowed) {
            throw new IllegalStateException("No se puede cambiar un pedido de " + current + " a " + next);
        }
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

    /** Libera la mesa salvo que ya la ocupe otro pedido en curso. */
    private void releaseTable(OrderModel order) {
        Long tableId = order.getTable().getId();
        if (orderRepository.existsByTableIdAndIdNotAndOrderStatusIn(tableId, order.getId(), IN_PROGRESS)) return;

        tableService.changeStatus(tableId, TableStatus.AVAILABLE);
        publishTableEvent("TABLE_STATUS_CHANGED", tableId, TableStatus.AVAILABLE.name());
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
        if (IN_PROGRESS.contains(order.getOrderStatus())) {
            moveInventory(Map.of(), quantitiesByProduct(order));
            releaseTable(order);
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
                    .orderStatus(order.getOrderStatus() != null ? order.getOrderStatus().name() : null)
                    .build();
            // Tras el commit: quien reciba el aviso ya puede leer los datos nuevos
            AfterCommit.run(() -> messagingTemplate.convertAndSend("/topic/orders", event));
            log.debug("WS published {} for order {}", type, event.getOrderId());
        } catch (Exception e) {
            log.warn("No se pudo publicar evento WS {}: {}", type, e.getMessage());
        }
    }

    private void publishTableEvent(String type, Long tableId, String status) {
        try {
            WsTableEvent event = WsTableEvent.builder()
                    .type(type)
                    .tableId(tableId)
                    .tableStatus(status)
                    .build();
            // Tras el commit: quien reciba el aviso ya puede leer los datos nuevos
            AfterCommit.run(() -> messagingTemplate.convertAndSend("/topic/tables", event));
            log.debug("WS published {} for table {}", type, tableId);
        } catch (Exception e) {
            log.warn("No se pudo publicar evento WS {}: {}", type, e.getMessage());
        }
    }
}
