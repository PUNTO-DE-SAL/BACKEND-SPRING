package team.upao.dev.shifts.service.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import team.upao.dev.common.dto.PaginationRequestDto;
import team.upao.dev.common.dto.PaginationResponseDto;
import team.upao.dev.common.utils.PaginationUtils;
import team.upao.dev.employees.model.EmployeeModel;
import team.upao.dev.employees.repository.IEmployeeRepository;
import team.upao.dev.exceptions.ResourceNotFoundException;
import team.upao.dev.shifts.dto.CloseShiftRequestDto;
import team.upao.dev.shifts.dto.OpenShiftRequestDto;
import team.upao.dev.shifts.dto.ShiftResponseDto;
import team.upao.dev.shifts.enums.ShiftStatus;
import team.upao.dev.shifts.mapper.ShiftMapper;
import team.upao.dev.shifts.model.ShiftModel;
import team.upao.dev.shifts.repository.IShiftRepository;
import team.upao.dev.shifts.service.ShiftService;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Slf4j
@Service
@RequiredArgsConstructor
public class ShiftServiceImpl implements ShiftService {

    private final IShiftRepository shiftRepository;
    private final IEmployeeRepository employeeRepository;
    private final ShiftMapper shiftMapper;

    @Override
    @Transactional
    public ShiftResponseDto open(OpenShiftRequestDto dto) {
        if (shiftRepository.existsByStatus(ShiftStatus.OPEN)) {
            throw new IllegalStateException("Ya existe un turno de caja abierto. Ciérralo antes de abrir uno nuevo.");
        }

        EmployeeModel employee = employeeRepository.findById(dto.getEmployeeId())
                .orElseThrow(() -> new ResourceNotFoundException("Empleado no encontrado con id: " + dto.getEmployeeId()));

        ShiftModel shift = ShiftModel.builder()
                .employee(employee)
                .openedAt(Instant.now())
                .initialAmount(dto.getInitialAmount())
                .status(ShiftStatus.OPEN)
                .notes(dto.getNotes())
                .build();

        ShiftModel saved = shiftRepository.save(shift);
        log.info("Turno abierto id={} por empleado={}", saved.getId(), employee.getId());
        return shiftMapper.toDto(saved);
    }

    @Override
    @Transactional
    public ShiftResponseDto close(Long id, CloseShiftRequestDto dto) {
        ShiftModel shift = shiftRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new ResourceNotFoundException("Turno no encontrado con id: " + id));

        if (shift.getStatus() == ShiftStatus.CLOSED) {
            throw new IllegalStateException("El turno ya está cerrado.");
        }

        Instant closedAt = Instant.now();

        // Calcular montos esperados y diferencia
        BigDecimal cashPayments = shiftRepository.sumCashPaymentsBetween(shift.getOpenedAt(), closedAt);
        // cashPayments está en centavos (la tabla payments almacena en centavos) → convertir a soles
        BigDecimal cashPaymentsSoles = cashPayments.divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
        BigDecimal expectedAmount = shift.getInitialAmount().add(cashPaymentsSoles);
        BigDecimal difference = dto.getFinalAmount().subtract(expectedAmount);

        shift.setClosedAt(closedAt);
        shift.setFinalAmount(dto.getFinalAmount());
        shift.setExpectedAmount(expectedAmount);
        shift.setDifference(difference);
        shift.setStatus(ShiftStatus.CLOSED);
        if (dto.getNotes() != null && !dto.getNotes().isBlank()) {
            String opening = shift.getNotes();
            shift.setNotes(opening == null || opening.isBlank()
                    ? dto.getNotes().trim()
                    : opening.trim() + "\nCierre: " + dto.getNotes().trim());
        }

        ShiftModel saved = shiftRepository.save(shift);
        log.info("Turno cerrado id={} | esperado={} | real={} | diferencia={}", id, expectedAmount, dto.getFinalAmount(), difference);
        return shiftMapper.toDto(saved);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<ShiftResponseDto> findCurrent() {
        return shiftRepository.findFirstByStatusOrderByOpenedAtDesc(ShiftStatus.OPEN)
                .map(shiftMapper::toDto);
    }

    @Override
    @Transactional(readOnly = true)
    public PaginationResponseDto<ShiftResponseDto> findAll(PaginationRequestDto paginationRequestDto) {
        Pageable pageable = PaginationUtils.getPageable(paginationRequestDto);
        Page<ShiftModel> page = shiftRepository.findAllByOrderByOpenedAtDesc(pageable);
        List<ShiftResponseDto> dtos = shiftMapper.toDto(page.getContent());
        return PaginationResponseDto.<ShiftResponseDto>builder()
                .content(dtos)
                .totalPages(page.getTotalPages())
                .totalElements(page.getTotalElements())
                .page(page.getNumber() + 1)
                .size(page.getSize())
                .empty(page.isEmpty())
                .build();
    }
}
