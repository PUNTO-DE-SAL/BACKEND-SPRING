package team.upao.dev.tables.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import team.upao.dev.common.dto.PaginationRequestDto;
import team.upao.dev.common.dto.PaginationResponseDto;
import team.upao.dev.common.utils.AfterCommit;
import team.upao.dev.common.utils.PaginationUtils;
import team.upao.dev.exceptions.DuplicateResourceException;
import team.upao.dev.exceptions.ResourceNotFoundException;
import team.upao.dev.orders.enums.OrderStatus;
import team.upao.dev.orders.repository.IOrderRepository;
import team.upao.dev.tables.dto.TableDto;
import team.upao.dev.tables.enums.TableStatus;
import team.upao.dev.tables.mapper.TableMapper;
import team.upao.dev.tables.model.TableModel;
import team.upao.dev.tables.repository.ITableRepository;
import team.upao.dev.tables.service.TableService;
import team.upao.dev.websocket.dto.WsTableEvent;

import java.util.List;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Slf4j
public class TableServiceImpl implements TableService {
    private final ITableRepository tableRepository;
    private final TableMapper tableMapper;
    private final IOrderRepository orderRepository;
    private final SimpMessagingTemplate messagingTemplate;

    @Override
    @Transactional(readOnly = true)
    public PaginationResponseDto<TableModel> findAll(PaginationRequestDto requestDto, TableStatus status) {
        // El orden siempre es por número de mesa
        final Pageable requested = PaginationUtils.getPageable(requestDto);
        final Pageable pageable = PageRequest.of(requested.getPageNumber(), requested.getPageSize());
        final Page<TableModel> entities;

        if (status != null) {
            entities = tableRepository.findAllActiveByStatus(pageable, status);
        } else {
            entities = tableRepository.findAllActive(pageable);
        }

        final List<TableModel> entitiesDto = entities.stream().toList();
        return new PaginationResponseDto<>(
                entitiesDto,
                entities.getTotalPages(),
                entities.getTotalElements(),
                entities.getSize(),
                entities.getNumber() + 1,
                entities.isEmpty()
        );
    }

    @Override
    @Transactional(readOnly = true)
    public TableModel findById(Long id) {
        return tableRepository
                .findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("No existe la mesa indicada"));
    }

    @Override
    @Transactional
    public TableModel findByIdForUpdate(Long id) {
        return tableRepository
                .findByIdForUpdate(id)
                .orElseThrow(() -> new ResourceNotFoundException("No existe la mesa indicada"));
    }

    @Override
    @Transactional(readOnly = true)
    public TableModel findByNumber(String number) {
        return tableRepository
                .findByNumberAndIsActiveTrue(number)
                .orElseThrow(() -> new ResourceNotFoundException("No existe la mesa " + number));
    }

    @Override
    @Transactional
    public TableModel create(TableDto table) {
        requireFreeNumber(table.getNumber(), null);
        TableModel saved = tableRepository.save(tableMapper.toEntity(table));
        publishTablesChanged(saved);
        return saved;
    }

    @Override
    @Transactional
    public TableModel update(Long id, TableDto table) {
        TableModel existing = findActiveForUpdate(id);
        requireFreeNumber(table.getNumber(), id);

        existing.setNumber(table.getNumber());
        existing.setCapacity(table.getCapacity());
        existing.setFloor(table.getFloor());

        publishTablesChanged(existing);
        return tableRepository.save(existing);
    }

    /** Una mesa con pedidos se retira en vez de borrarse: su historial de ventas la sigue necesitando. */
    @Override
    @Transactional
    public String delete(Long id) {
        // Con la mesa bloqueada nadie puede abrirle un pedido mientras se elimina
        TableModel table = findActiveForUpdate(id);
        if (orderRepository.existsByTableIdAndOrderStatusIn(id, OrderStatus.OPEN)) {
            throw new IllegalStateException("La mesa " + table.getNumber()
                    + " tiene un pedido abierto: cóbralo o cancélalo antes de eliminarla");
        }

        if (orderRepository.existsByTableId(id)) {
            table.setIsActive(false);
            tableRepository.save(table);
        } else {
            tableRepository.delete(table);
        }

        publishTablesChanged(table);
        return "Mesa " + table.getNumber() + " eliminada";
    }

    @Override
    @Transactional
    public TableModel changeStatus(Long id, TableStatus status) {
        TableModel table = findById(id);

        table.setStatus(status);
        tableRepository.save(table);

        return table;
    }

    private TableModel findActiveForUpdate(Long id) {
        TableModel table = findByIdForUpdate(id);
        if (!table.getIsActive()) throw new ResourceNotFoundException("La mesa ya fue eliminada");
        return table;
    }

    private void requireFreeNumber(String number, Long ownId) {
        tableRepository.findByNumberAndIsActiveTrue(number)
                .filter(other -> !other.getId().equals(ownId))
                .ifPresent(other -> {
                    throw new DuplicateResourceException("Ya existe la mesa " + number);
                });
    }

    /** Sin estado: las pantallas abiertas recargan las mesas, pero no muestran un aviso. */
    private void publishTablesChanged(TableModel table) {
        WsTableEvent event = WsTableEvent.builder()
                .type("TABLES_CHANGED")
                .tableId(table.getId())
                .tableNumber(table.getNumber())
                .build();
        AfterCommit.run(() -> {
            try {
                messagingTemplate.convertAndSend("/topic/tables", event);
            } catch (Exception e) {
                log.warn("No se pudo avisar el cambio de mesas: {}", e.getMessage());
            }
        });
    }
}
