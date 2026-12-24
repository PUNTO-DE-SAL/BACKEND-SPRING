package team.upao.dev.orders.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import team.upao.dev.common.dto.PaginationRequestDto;
import team.upao.dev.common.dto.PaginationResponseDto;
import team.upao.dev.orders.dto.*;
import team.upao.dev.orders.enums.OrderStatus;
import team.upao.dev.orders.service.OrderService;

import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

@PreAuthorize("hasAnyRole('MESERO','CAJERO','COCINERO','GERENTE','ADMINISTRADOR')")
@RestController
@RequiredArgsConstructor
@RequestMapping("orders")
public class OrderController {
    private final OrderService orderService;

    @PostMapping("/create")
    public ResponseEntity<OrderResponseDto> create(@RequestBody @Valid OrderRequestDto order) {
        return ResponseEntity.status(org.springframework.http.HttpStatus.CREATED)
                .body(orderService.create(order));
    }

    @PatchMapping("/product-orders/serve")
    public ResponseEntity<OrderResponseDto> serveProductOrder(@Valid @RequestBody ServeProductOrderRequestDto request) {
        return ResponseEntity.ok(orderService.serveProductOrder(request));
    }

    /** Los filtros se combinan; from y to son días completos del restaurante. */
    @GetMapping
    public ResponseEntity<PaginationResponseDto<OrderResponseDto>> findAll(@ModelAttribute @Valid PaginationRequestDto requestDto,
                                                                           @RequestParam(required = false) List<OrderStatus> status,
                                                                           @RequestParam(defaultValue = "") String tableNumber,
                                                                           @RequestParam(required = false) LocalDate from,
                                                                           @RequestParam(required = false) LocalDate to) {
        return ResponseEntity.ok(orderService.findAll(requestDto, status, tableNumber, from, to));
    }

    @PostMapping("/filter-array-status")
    public ResponseEntity<PaginationResponseDto<OrderResponseDto>> findAllByArrayStatus(@ModelAttribute @Valid PaginationRequestDto requestDto,
                                                                                        @RequestBody String[] status) {
        List<OrderStatus> statusList = Arrays.stream(status)
                .map(OrderStatus::valueOf)
                .toList();
        return ResponseEntity.ok(orderService.findAllByArrayStatus(requestDto, statusList));
    }

    @PostMapping("/filter-by-tables-and-status")
    public ResponseEntity<PaginationResponseDto<OrderResponseDto>> findAllByTablesAndStatus(@ModelAttribute @Valid PaginationRequestDto requestDto,
                                                                                            @RequestBody @Valid OrderFilterDto orderFilterDto) {
        return ResponseEntity.ok(orderService
                .findAllByTablesAndStatus(requestDto, orderFilterDto.getTableIds(), orderFilterDto.getOrderStatus()));
    }

    @GetMapping("/{id}")
    public ResponseEntity<OrderResponseDto> findById(@PathVariable UUID id) {
        return ResponseEntity.ok(orderService.findById(id));
    }

    @GetMapping("/by-tableId/{tableId}")
    public ResponseEntity<PaginationResponseDto<OrderResponseDto>> findByTableId(@ModelAttribute @Valid PaginationRequestDto requestDto,
                                                                                 @PathVariable Long tableId) {
        return ResponseEntity.ok(orderService.findAllByTableId(requestDto, tableId));
    }

    @GetMapping("/by-table-number/{number}")
    public ResponseEntity<PaginationResponseDto<OrderResponseDto>> findByTableNumber(@ModelAttribute @Valid PaginationRequestDto requestDto,
                                                                                     @PathVariable String number) {
        return ResponseEntity.ok(orderService.findAllByTableNumber(requestDto, number));
    }

    @PostMapping("/tables")
    public ResponseEntity<List<OrderResponseDto>> findByTableIds(@RequestBody Long[] tableIds) {
        List<Long> ids = List.of(tableIds);
        return ResponseEntity.ok(orderService.findByTableIds(ids));
    }

    @PutMapping("/{id}")
    public ResponseEntity<OrderResponseDto> update(@PathVariable UUID id, @RequestBody @Valid OrderRequestDto order) {
        return ResponseEntity.ok(orderService.update(id, order));
    }

    @PatchMapping("/status")
    public ResponseEntity<OrderResponseDto> changeStatus(@RequestBody @Valid ChangeOrderStatusDto order) {
        return ResponseEntity.ok(orderService.changeStatus(order));
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasRole('ADMINISTRADOR')")
    public ResponseEntity<String> delete(@PathVariable UUID id) {
        return ResponseEntity.ok(orderService.delete(id));
    }
}
