package team.upao.dev.pensionistas.service.impl;

import team.upao.dev.common.utils.BusinessTime;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import team.upao.dev.common.dto.PaginationRequestDto;
import team.upao.dev.common.dto.PaginationResponseDto;
import team.upao.dev.common.utils.PaginationUtils;
import team.upao.dev.customers.model.CustomerModel;
import team.upao.dev.customers.service.CustomerService;
import team.upao.dev.exceptions.ResourceNotFoundException;
import team.upao.dev.pensionistas.dto.PensionistaConsumoResponseDto;
import team.upao.dev.pensionistas.dto.PensionistaRequestDto;
import team.upao.dev.pensionistas.dto.PensionistaResponseDto;
import team.upao.dev.pensionistas.mapper.PensionistaMapper;
import team.upao.dev.pensionistas.model.PensionistaConsumoModel;
import team.upao.dev.pensionistas.model.PensionistaModel;
import team.upao.dev.pensionistas.repository.IPensionistaConsumoRepository;
import team.upao.dev.pensionistas.repository.IPensionistaRepository;
import team.upao.dev.pensionistas.service.PensionistaService;
import team.upao.dev.separaciones.model.SeparacionModel;
import team.upao.dev.separaciones.repository.ISeparacionRepository;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class PensionistaServiceImpl implements PensionistaService {

    private final IPensionistaRepository pensionistaRepository;
    private final IPensionistaConsumoRepository consumoRepository;
    private final CustomerService customerService;
    private final ISeparacionRepository separacionRepository;
    private final PensionistaMapper mapper;
    private final EntityManager entityManager;

    @Override
    @Transactional
    public PensionistaResponseDto create(PensionistaRequestDto dto) {
        CustomerModel customer = customerService.findModelById(dto.getCustomerId());
        PensionistaModel model = mapper.toModel(dto);
        model.setStartDate(BusinessTime.today());
        model.setCustomer(customer);

        log.info("Creando pensionista: {}", customer.getName());
        return toDto(pensionistaRepository.save(model));
    }

    @Override
    public PaginationResponseDto<PensionistaResponseDto> findAll(PaginationRequestDto requestDto) {
        Pageable pageable = PaginationUtils.getPageable(requestDto);
        Page<PensionistaModel> page = pensionistaRepository.findAll(pageable);
        List<PensionistaResponseDto> dtos = toDto(page.getContent());
        return new PaginationResponseDto<>(
                dtos,
                page.getTotalPages(),
                page.getTotalElements(),
                page.getSize(),
                page.getNumber() + 1,
                page.isEmpty()
        );
    }

    @Override
    public PensionistaResponseDto findById(Long id) {
        return toDto(findModelById(id));
    }

    @Override
    public PensionistaModel findModelById(Long id) {
        return pensionistaRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Pensionista no encontrado con id: " + id));
    }

    @Override
    @Transactional
    public PensionistaResponseDto update(Long id, PensionistaRequestDto dto) {
        PensionistaModel model = findForUpdate(id);
        model.setCustomer(customerService.findModelById(dto.getCustomerId()));
        model.setNotes(dto.getNotes());
        // Rige desde el siguiente menú; los créditos solo se agregan renovando
        model.setPlanPricePerMeal(dto.getPlanPricePerMeal());
        return toDto(pensionistaRepository.save(model));
    }

    @Override
    public PensionistaResponseDto partialUpdate(Long id, PensionistaResponseDto dto) {
        return null;
    }

    @Override
    @Transactional
    public String delete(Long id) {
        PensionistaModel model = findModelById(id);
        model.setActive(false);
        pensionistaRepository.save(model);
        return "Pensionista con id " + id + " desactivado";
    }

    @Override
    public List<PensionistaResponseDto> findAllActive() {
        return toDto(pensionistaRepository.findAllByActiveTrue());
    }

    @Override
    public List<PensionistaConsumoResponseDto> findConsumos(Long pensionistaId) {
        findModelById(pensionistaId);
        return mapper.toConsumoDto(
                consumoRepository.findAllByPensionistaIdOrderByDateDesc(pensionistaId)
        );
    }

    @Override
    @Transactional
    public PensionistaResponseDto renew(Long id, Integer additionalCredits) {
        PensionistaModel model = findForUpdate(id);
        double added = additionalCredits * model.getPlanPricePerMeal();

        model.setCreditsRemaining(model.getCreditsRemaining() + additionalCredits);
        model.setPlanCredits(model.getPlanCredits() + additionalCredits);
        model.setPlanTotalPaid(model.getPlanTotalPaid() + added);
        model.setActive(true);

        log.info("Renovando plan de pensionista {}: +{} créditos", model.getCustomer().getName(), additionalCredits);
        return toDto(pensionistaRepository.save(model));
    }

    @Override
    @Transactional
    public PensionistaModel requireCredits(Long id, int credits) {
        PensionistaModel pensionista = findForUpdate(id);
        int reserved = reservedCredits(List.of(pensionista)).getOrDefault(id, 0);
        int available = pensionista.getCreditsRemaining() - reserved;
        if (!pensionista.getActive() || available < credits) {
            throw new IllegalStateException("Esta separación usa " + credits + (credits == 1 ? " crédito" : " créditos")
                    + " y al pensionista le quedan " + Math.max(0, available)
                    + (reserved > 0 ? " (tiene " + reserved + " en separaciones sin entregar)" : ""));
        }
        return pensionista;
    }

    @Override
    @Transactional
    public void registrarConsumo(PensionistaModel pensionista, SeparacionModel separacion) {
        // Ya se había leído sin bloquear: hay que releer los créditos que quedan
        entityManager.refresh(pensionista, LockModeType.PESSIMISTIC_WRITE);
        int credits = separacion.getCredits();
        if (pensionista.getCreditsRemaining() < credits) {
            throw new IllegalStateException("La separación usa " + credits + " créditos y al pensionista le quedan "
                    + pensionista.getCreditsRemaining());
        }

        consumoRepository.save(PensionistaConsumoModel.builder()
                .pensionista(pensionista)
                .separacion(separacion)
                .date(BusinessTime.today())
                .credits(credits)
                .priceApplied(separacion.getTotalPrice())
                .build());

        pensionista.setCreditsRemaining(pensionista.getCreditsRemaining() - credits);
        if (pensionista.getCreditsRemaining() == 0) {
            pensionista.setActive(false);
            log.info("Pensionista {} agotó sus créditos, plan desactivado", pensionista.getId());
        }
        pensionistaRepository.save(pensionista);
    }

    private PensionistaModel findForUpdate(Long id) {
        return pensionistaRepository.findByIdForUpdate(id)
                .orElseThrow(() -> new ResourceNotFoundException("Pensionista no encontrado con id: " + id));
    }

    private Map<Long, Integer> reservedCredits(List<PensionistaModel> pensionistas) {
        if (pensionistas.isEmpty()) return Map.of();
        return separacionRepository.findReservedCredits(pensionistas.stream().map(PensionistaModel::getId).toList()).stream()
                .collect(Collectors.toMap(ISeparacionRepository.ReservedCredits::getPensionistaId, row -> row.getCredits().intValue()));
    }

    private PensionistaResponseDto toDto(PensionistaModel pensionista) {
        return toDto(List.of(pensionista)).getFirst();
    }

    private List<PensionistaResponseDto> toDto(List<PensionistaModel> pensionistas) {
        Map<Long, Integer> reserved = reservedCredits(pensionistas);
        return pensionistas.stream()
                .map(pensionista -> mapper.toDto(pensionista, reserved.getOrDefault(pensionista.getId(), 0)))
                .toList();
    }
}
