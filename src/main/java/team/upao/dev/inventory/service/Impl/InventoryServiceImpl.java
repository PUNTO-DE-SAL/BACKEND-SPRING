package team.upao.dev.inventory.service.Impl;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import team.upao.dev.common.dto.PaginationRequestDto;
import team.upao.dev.common.dto.PaginationResponseDto;
import team.upao.dev.common.utils.AfterCommit;
import team.upao.dev.common.utils.PaginationUtils;
import team.upao.dev.websocket.SoldOutNotifier;
import team.upao.dev.websocket.dto.WsStockEvent;
import team.upao.dev.exceptions.ResourceNotFoundException;
import team.upao.dev.inventory.dto.InventoryFilterDto;
import team.upao.dev.inventory.dto.InventoryRequestDto;
import team.upao.dev.inventory.dto.InventoryResponseDto;
import team.upao.dev.inventory.dto.InventoryUpdateDto;
import team.upao.dev.inventory.enums.InventoryType;
import team.upao.dev.inventory.enums.UnitOfMeasure;
import team.upao.dev.inventory.mapper.InventoryMapper;
import team.upao.dev.inventory.model.InventoryModel;
import team.upao.dev.inventory.repository.IInventoryRepository;
import team.upao.dev.inventory.repository.IProductInventoryRepository;
import team.upao.dev.inventory.service.InventoryConversionService;
import team.upao.dev.inventory.service.InventoryService;
import team.upao.dev.inventory.service.InventoryValidationService;

@Service
@RequiredArgsConstructor
@Slf4j
public class InventoryServiceImpl implements InventoryService {

    private final IInventoryRepository inventoryRepository;
    private final IProductInventoryRepository productInventoryRepository;
    private final InventoryMapper inventoryMapper;
    private final InventoryValidationService validationService;
    private final InventoryConversionService conversionService;
    private final SimpMessagingTemplate messagingTemplate;
    private final SoldOutNotifier soldOutNotifier;

    @Override
    @Transactional
    public InventoryResponseDto create(InventoryRequestDto request) {
        log.info("Creando nuevo ítem de inventario: {}", request.getName());
        
        //Validar cantidad
        validationService.validateStock(request.getQuantity());
        
        //Validar unidad
        validationService.validateUnit(request.getUnitOfMeasure());

        validationService.validateTypeAndUnitConsistency(
            request.getType(),
            request.getUnitOfMeasure(),
            request.getQuantity()
        );
        
        //Validar nombre único
        boolean nameExists = inventoryRepository.findByNameIgnoreCase(request.getName()).isPresent();
        validationService.validateUniqueInventoryName(request.getName(), nameExists);
        
        InventoryModel model = inventoryMapper.toModel(request);
        InventoryModel saved = inventoryRepository.save(model);
        
        log.info("Ítem creado exitosamente - ID: {}, Name: {}", saved.getId(), saved.getName());
        return inventoryMapper.toDto(saved);
    }

    @Override
    @Transactional(readOnly = true)
    public InventoryResponseDto getInventoryById(Long id) {
        log.info("Buscando Item con ID: {}", id);
        InventoryModel model = inventoryRepository.findById(id)
            .orElseThrow(() -> {
                log.error("Item no encontrado: {}", id);
                return new ResourceNotFoundException(
                    String.format("Item con ID %d no encontrado", id)
                );
            });
        return inventoryMapper.toDto(model);
    }

    @Override
    @Transactional(readOnly = true)
    public PaginationResponseDto<InventoryResponseDto> findAll(PaginationRequestDto requestDto, InventoryType type) {
        final Pageable pageable = PaginationUtils.getPageable(requestDto);
        final Page<InventoryModel> entities;
        
        if (type != null) {
            entities = inventoryRepository.findAllByType(pageable, type);
        } else {
            entities = inventoryRepository.findAll(pageable);
        }

        // Mapear entities a DTOs
        final List<InventoryResponseDto> inventoryResponseDtos = inventoryMapper.toDto(entities.getContent());
        
        // Retornar respuesta con metadatos de paginación
        return new PaginationResponseDto<>(
            inventoryResponseDtos,
            entities.getTotalPages(),      // Total de páginas
            entities.getTotalElements(),   // Total de elementos
            entities.getSize(),            // Elementos por página
            entities.getNumber() + 1,      // Número de página actual (1-indexed)
            entities.isEmpty()             // ¿Está vacío?
        );
    }

    @Override
    @Transactional(readOnly = true)
    public PaginationResponseDto<InventoryResponseDto> findAllByArrayTypes(PaginationRequestDto requestDto,
                                                                            List<InventoryType> types) {
        final Pageable pageable = PaginationUtils.getPageable(requestDto);
        final Page<InventoryModel> entities = inventoryRepository.findAllByTypeIn(pageable, types);
        final List<InventoryResponseDto> inventoryResponseDtos = inventoryMapper.toDto(entities.getContent());
        return new PaginationResponseDto<>(
                inventoryResponseDtos,
                entities.getTotalPages(),
                entities.getTotalElements(),
                entities.getSize(),
                entities.getNumber() + 1,
                entities.isEmpty()
        );
    }

    @Override
    @Transactional(readOnly = true)
    public PaginationResponseDto<InventoryResponseDto> searchByName(PaginationRequestDto requestDto, 
                                                                    String searchTerm) {
        log.info("Buscando inventario por nombre: '{}' - page={}", searchTerm, requestDto.getPage());
        
        final Pageable pageable = PaginationUtils.getPageable(requestDto);
        
        final Page<InventoryModel> entities = inventoryRepository.searchByName(searchTerm, pageable);
        final List<InventoryResponseDto> dtos = inventoryMapper.toDto(entities.getContent());
        
        log.debug("Búsqueda encontró {} resultados", entities.getTotalElements());
        return new PaginationResponseDto<>(
            dtos,
            entities.getTotalPages(),
            entities.getTotalElements(),
            entities.getSize(),
            entities.getNumber() + 1,
            entities.isEmpty()
        );
    }

    @Override
    @Transactional(readOnly = true)
    public PaginationResponseDto<InventoryResponseDto> findOutOfStockItems(PaginationRequestDto requestDto) {
        log.info("Buscando ítems agotados - page={}", requestDto.getPage());
        
        final Pageable pageable = PaginationUtils.getPageable(requestDto);
        
        final Page<InventoryModel> entities = inventoryRepository.findOutOfStockItems(pageable);
        final List<InventoryResponseDto> dtos = inventoryMapper.toDto(entities.getContent());
        
        if (!entities.isEmpty()) {
            log.error("ALERTA: Se encontraron {} ítems agotados", entities.getTotalElements());
        }
        
        return new PaginationResponseDto<>(
            dtos,
            entities.getTotalPages(),
            entities.getTotalElements(),
            entities.getSize(),
            entities.getNumber() + 1,
            entities.isEmpty()
        );
    }

    @Override
    @Transactional(readOnly = true)
    public PaginationResponseDto<InventoryResponseDto> findAllByNameAndType(PaginationRequestDto requestDto, 
                                                                        InventoryFilterDto filter) {
        log.info("Filtrando inventario: type={}, searchTerm={}", 
            filter.getType(), filter.getSearchTerm());
        
        final Pageable pageable = PaginationUtils.getPageable(requestDto);
        final Page<InventoryModel> entities;
        
        // Lógica de filtrado según criterios disponibles
        if (filter.getType() != null &&
            filter.getSearchTerm() != null && !filter.getSearchTerm().isEmpty()) {
            //  Ambos criterios: tipo + búsqueda
            log.debug("Aplicando filtro completo: type + nombre");
            entities = inventoryRepository.findByTypeAndName(
                filter.getType(), 
                filter.getSearchTerm(), 
                pageable
            );
        } else if (filter.getType() != null) {
            // Solo tipo
            log.debug("Filtro por tipo: {}", filter.getType());
            entities = inventoryRepository.findAllByType(pageable, filter.getType());
        } else if (filter.getSearchTerm() != null && !filter.getSearchTerm().isEmpty()) {
            //  Solo nombre
            log.debug("Filtro por nombre: {}", filter.getSearchTerm());
            entities = inventoryRepository.searchByName(filter.getSearchTerm(), pageable);
        } else {
            //  Sin filtros
            log.debug("Sin filtros, retornando todos");
            entities = inventoryRepository.findAll(pageable);
        }
        
        final List<InventoryResponseDto> dtos = inventoryMapper.toDto(entities.getContent());
        return new PaginationResponseDto<>(
            dtos,
            entities.getTotalPages(),
            entities.getTotalElements(),
            entities.getSize(),
            entities.getNumber() + 1,
            entities.isEmpty()
        );
    }

    @Override
    @Transactional
    public InventoryResponseDto update(Long id, InventoryUpdateDto request) {
        log.info("Actualizando inventario con ID: {}", id);
        
        // Bloqueado: una venta simultánea espera y descuenta sobre lo que se guarde aquí
        InventoryModel existing = inventoryRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new ResourceNotFoundException("Inventario con ID " + id + " no encontrado"));

        InventoryType oldType = existing.getType();
        UnitOfMeasure oldUnit = existing.getUnitOfMeasure();
        
        // Solo actualizar si el campo tiene un valor no nulo
        if (request.getName() != null) {
            existing.setName(request.getName());
        }
        if (request.getQuantity() != null) {
            validationService.validateStock(request.getQuantity());
            boolean sameUnit = request.getUnitOfMeasure() == null || request.getUnitOfMeasure() == oldUnit;
            existing.setQuantity(request.getPreviousQuantity() != null && sameUnit
                    ? existing.getQuantity().add(request.getQuantity()).subtract(request.getPreviousQuantity()).max(BigDecimal.ZERO)
                    : request.getQuantity());
        }
        if (request.getMinStock() != null) {
            existing.setMinStock(request.getMinStock());
        }
        if (request.getType() != null) {
            existing.setType(request.getType());
        }
        if (request.getUnitOfMeasure() != null) {
            validationService.validateUnit(request.getUnitOfMeasure());
            if (request.getUnitOfMeasure() != oldUnit) changeUnit(existing, request);
        }

        try {
            // Validar coherencia general
            validationService.validateTypeAndUnitConsistency(
                existing.getType(),
                existing.getUnitOfMeasure(),
                existing.getQuantity()
            );
            
            // Validar cambios específicos si hubo modificaciones
            if (!oldType.equals(existing.getType())) {
                validationService.validateTypeChange(
                    oldType, 
                    existing.getType(), 
                    existing.getUnitOfMeasure(), 
                    existing.getQuantity()
                );
            }
            
            if (!oldUnit.equals(existing.getUnitOfMeasure())) {
                validationService.validateUnitChange(
                    existing.getType(), 
                    oldUnit, 
                    existing.getUnitOfMeasure(), 
                    existing.getQuantity()
                );
            }
        } catch (IllegalArgumentException e) {
            log.error(" Validación de actualización fallida: {}", e.getMessage());
            throw e;
        }
        
        InventoryModel updated = inventoryRepository.save(existing);
        soldOutNotifier.changed();
        
        log.info("Inventario actualizado: {}", id);
        return inventoryMapper.toDto(updated);
    }

    /** Lo que no se envió en la unidad nueva se convierte; entre unidades incompatibles no hay conversión posible. */
    private void changeUnit(InventoryModel item, InventoryUpdateDto request) {
        UnitOfMeasure from = item.getUnitOfMeasure();
        UnitOfMeasure to = request.getUnitOfMeasure();
        if (from.isCompatible(to)) {
            if (request.getQuantity() == null) item.setQuantity(convertStock(item.getQuantity(), from, to));
            if (request.getMinStock() == null) item.setMinStock(convertStock(item.getMinStock(), from, to));
        } else if (productInventoryRepository.existsByInventoryId(item.getId())) {
            throw new IllegalStateException(item.getName() + " se usa en recetas medidas en " + from.getSymbol()
                    + ": quítalo de ellas antes de cambiarlo a " + to.getSymbol());
        } else if (request.getQuantity() == null) {
            throw new IllegalArgumentException("Indica la cantidad en " + to.getSymbol() + ": no se puede convertir desde " + from.getSymbol());
        }
        item.setUnitOfMeasure(to);
    }

    private static BigDecimal convertStock(BigDecimal quantity, UnitOfMeasure from, UnitOfMeasure to) {
        return from.convertTo(quantity, to).setScale(6, RoundingMode.HALF_UP);
    }

    @Override
    @Transactional
    public void deductStock(Long inventoryId, BigDecimal quantity, UnitOfMeasure unit) {
        log.info("Deduciendo {} unidades del inventario ID: {}", quantity, inventoryId);
        
        validationService.validateQuantity(quantity);
        validationService.validateUnit(unit);

        InventoryModel inventory = findModelById(inventoryId);
        
        log.debug("Inventario actual: {} {} {}", 
            inventory.getQuantity(), inventory.getUnitOfMeasure().getSymbol(), inventory.getName());

        if (!unit.isCompatible(inventory.getUnitOfMeasure())) {
            log.error("Unidades incompatibles: {} vs {}", 
                unit.getSymbol(), inventory.getUnitOfMeasure().getSymbol());
            throw new IllegalArgumentException(
                String.format(
                    "Unidad incompatible. Se intenta descontar en %s pero el inventario usa %s",
                    unit.getSymbol(), inventory.getUnitOfMeasure().getSymbol()
                )
            );
        }

        BigDecimal quantityInInventoryUnit = conversionService.convert(quantity, unit, inventory.getUnitOfMeasure());

        log.debug("Cantidad convertida: {} {} = {} {}", 
            quantity, unit.getSymbol(),
            quantityInInventoryUnit, inventory.getUnitOfMeasure().getSymbol());
        
        if (inventoryRepository.deductQuantity(inventoryId, quantityInInventoryUnit) == 0) {
            throw new IllegalArgumentException("Stock insuficiente de " + inventory.getName());
        }
        notifyIfLow(inventory, quantityInInventoryUnit);
    }

    @Override
    @Transactional(readOnly = true)
    public List<InventoryResponseDto> findLowStock() {
        return inventoryMapper.toDto(inventoryRepository.findLowStock());
    }

    /** Avisa al cruzar el mínimo y al agotarse, no en cada venta intermedia. */
    private void notifyIfLow(InventoryModel inventory, BigDecimal deducted) {
        // La entidad puede tener la cantidad anterior: el descuento va directo a la base
        BigDecimal left = inventoryRepository.getQuantityById(inventory.getId()).orElseThrow();
        BigDecimal minimum = inventory.getMinStock();
        boolean crossedMinimum = left.compareTo(minimum) <= 0 && left.add(deducted).compareTo(minimum) > 0;
        if (!crossedMinimum && left.signum() > 0) return;

        WsStockEvent event = new WsStockEvent("STOCK_LOW", inventory.getId(), inventory.getName(),
                left.stripTrailingZeros(), inventory.getUnitOfMeasure());
        AfterCommit.run(() -> {
            try {
                messagingTemplate.convertAndSend("/topic/inventory", event);
            } catch (Exception e) {
                log.warn("No se pudo avisar el stock bajo: {}", e.getMessage());
            }
        });
    }

    @Override
    @Transactional
    public void restoreStock(Long inventoryId, BigDecimal quantity, UnitOfMeasure unit) {
        log.info("Restaurando {} {} al inventario ID: {}", quantity, unit.getSymbol(), inventoryId);
        
        validationService.validateQuantity(quantity);
        validationService.validateUnit(unit);

        InventoryModel inventory = findModelById(inventoryId);
        
        log.debug("Inventario actual antes de restaurar: {} {} {}", 
            inventory.getQuantity(), inventory.getUnitOfMeasure().getSymbol(), inventory.getName());

        if (!unit.isCompatible(inventory.getUnitOfMeasure())) {
            log.error("Unidades incompatibles para restaurar: {} vs {}", 
                unit.getSymbol(), inventory.getUnitOfMeasure().getSymbol());
            throw new IllegalArgumentException(
                String.format(
                    "Unidad incompatible. Se intenta restaurar en %s pero el inventario usa %s",
                    unit.getSymbol(), inventory.getUnitOfMeasure().getSymbol()
                )
            );
        }

        BigDecimal quantityInInventoryUnit = conversionService.convert(quantity, unit, inventory.getUnitOfMeasure());

        log.debug("Cantidad a restaurar convertida: {} {} = {} {}", 
            quantity, unit.getSymbol(),
            quantityInInventoryUnit, inventory.getUnitOfMeasure().getSymbol());
        
        inventoryRepository.addQuantity(inventoryId, quantityInInventoryUnit);
    }

    @Override
    @Transactional(readOnly = true)
    public boolean hasEnoughStock(Long inventoryId, BigDecimal quantity, UnitOfMeasure unit) {
        log.debug("Verificando stock - ID: {}, requerido: {}", inventoryId, quantity);
        
        try {
            validationService.validateQuantity(quantity);
            validationService.validateUnit(unit);
            
            InventoryModel inventory = findModelById(inventoryId);
            
            if (!unit.isCompatible(inventory.getUnitOfMeasure())) {
                log.warn("Unidades incompatibles - asumiendo sin stock");
                return false;
            }
            
            BigDecimal quantityInInventoryUnit = conversionService.convert(quantity, unit, inventory.getUnitOfMeasure());
            
            boolean hasStock = inventory.getQuantity().compareTo(quantityInInventoryUnit) >= 0;
            
            log.debug("Verificación: {} → Stock: {} {}", 
                hasStock ? "Suficiente" : "Insuficiente",
                inventory.getQuantity(), inventory.getUnitOfMeasure().getSymbol());
            
            return hasStock;
        } catch (Exception e) {
            log.error("Error al verificar stock: {}", e.getMessage());
            return false;
        }
    }

    @Override
    @Transactional(readOnly = true)
    public InventoryModel findModelById(Long id) {
        return inventoryRepository.findById(id)
            .orElseThrow(() -> new ResourceNotFoundException(
                String.format("Inventario con ID %d no encontrado", id)
            ));
    }

    @Override
    @Transactional
    public void delete(Long id) {
        log.info("Eliminando inventario con ID: {}", id);
        
        if (!inventoryRepository.existsById(id)) {
            log.error("Inventario no encontrado para eliminar: {}", id);
            throw new ResourceNotFoundException(
                String.format("Inventario con ID %d no encontrado", id)
            );
        }
        
        inventoryRepository.deleteById(id);
        log.info("Inventario eliminado: {}", id);
    }

}