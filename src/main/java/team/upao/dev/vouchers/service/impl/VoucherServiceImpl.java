package team.upao.dev.vouchers.service.impl;

import java.util.Objects;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import team.upao.dev.common.utils.SearchText;
import team.upao.dev.vouchers.dto.VoucherFilterDto;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import team.upao.dev.common.dto.PaginationRequestDto;
import team.upao.dev.common.dto.PaginationResponseDto;
import team.upao.dev.common.utils.BusinessTime;
import team.upao.dev.common.utils.PaginationUtils;
import team.upao.dev.customers.model.CustomerModel;
import team.upao.dev.customers.service.CustomerService;
import team.upao.dev.exceptions.NubefactRejectedException;
import team.upao.dev.exceptions.NubefactUnavailableException;
import team.upao.dev.exceptions.ResourceNotFoundException;
import team.upao.dev.integrations.nubefact.client.NubefactClient;
import team.upao.dev.integrations.nubefact.dto.NubefactDocument;
import team.upao.dev.integrations.nubefact.dto.NubefactReference;
import team.upao.dev.integrations.nubefact.dto.NubefactReply;
import team.upao.dev.orders.utils.OrderPricing;
import team.upao.dev.payments.model.PaymentModel;
import team.upao.dev.payments.repository.IPaymentRepository;
import team.upao.dev.vouchers.config.BillingSettings;
import team.upao.dev.vouchers.dto.BillingSettingsDto;
import team.upao.dev.vouchers.dto.IssueVoucherDto;
import team.upao.dev.vouchers.dto.VoucherResponseDto;
import team.upao.dev.vouchers.enums.IgvPlan;
import team.upao.dev.vouchers.enums.VoucherStatus;
import team.upao.dev.vouchers.enums.VoucherType;
import team.upao.dev.vouchers.mapper.VoucherMapper;
import team.upao.dev.vouchers.model.VoucherModel;
import team.upao.dev.vouchers.repository.IVoucherRepository;
import team.upao.dev.vouchers.service.VoucherService;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Cada operación guarda su intención, llama a Nubefact sin transacción abierta y luego guarda el resultado.
 * Así un corte a mitad de camino deja un comprobante PENDING o VOIDING que se puede aclarar, no uno perdido.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class VoucherServiceImpl implements VoucherService {
    /** Un número con o sin serie y ceros a la izquierda: B001-000006, b001-6 o 6. */
    private static final Pattern VOUCHER_NUMBER = Pattern.compile("(?:(\\w{4})\\s*-\\s*)?0*([1-9]\\d*)");

    private static final DateTimeFormatter ISSUE_DATE = DateTimeFormatter.ofPattern("dd-MM-yyyy");
    /** Desde este total SUNAT exige identificar al cliente de una boleta. */
    private static final BigDecimal IDENTIFICATION_THRESHOLD = new BigDecimal("700");
    private static final String UNIDENTIFIED = "-";
    /** SUNAT suele responder en el día: pasado este plazo hay que revisarlo a mano. */
    private static final Duration SUNAT_DEADLINE = Duration.ofDays(2);
    private static final Duration REFRESH_WINDOW = Duration.ofDays(15);

    private final IVoucherRepository voucherRepository;
    private final IPaymentRepository paymentRepository;
    private final CustomerService customerService;
    private final VoucherMapper voucherMapper;
    private final NubefactClient nubefact;
    private final BillingSettings settings;
    private final TransactionTemplate transaction;
    private final EntityManager entityManager;

    @Override
    @Transactional(readOnly = true)
    public PaginationResponseDto<VoucherResponseDto> findAll(PaginationRequestDto paginationRequestDto, VoucherFilterDto filter) {
        String text = Objects.requireNonNullElse(filter.q(), "").trim();
        Matcher number = VOUCHER_NUMBER.matcher(text);
        boolean isNumber = number.matches();
        String series = isNumber && number.group(1) != null ? number.group(1).toUpperCase(Locale.ROOT) : "";
        Page<VoucherModel> entities = voucherRepository.search(filter.status(),
                BusinessTime.filterStart(filter.from()), BusinessTime.filterEnd(filter.to()),
                series, isNumber ? number.group(2) : "", SearchText.containsUnlessShortNumber(text),
                PaginationUtils.getPageable(paginationRequestDto));
        return PaginationResponseDto.<VoucherResponseDto>builder()
                .content(voucherMapper.toDto(entities.getContent()))
                .page(entities.getNumber() + 1)
                .totalElements(entities.getTotalElements())
                .totalPages(entities.getTotalPages())
                .size(entities.getSize())
                .empty(entities.isEmpty())
                .build();
    }

    @Override
    public BillingSettingsDto settings() {
        return new BillingSettingsDto(settings.isEnabled(), settings.getProblem(), settings.igvRate(),
                settings.series(VoucherType.RECEIPT), settings.series(VoucherType.INVOICE));
    }

    @Override
    @Transactional(readOnly = true)
    public List<VoucherResponseDto> findUnresolved() {
        return voucherMapper.toDto(voucherRepository.findUnresolved(Instant.now().minus(SUNAT_DEADLINE)));
    }

    // ── Emisión ──────────────────────────────────────────────────────

    @Override
    public VoucherResponseDto issue(IssueVoucherDto request) {
        settings.requireEnabled();
        Long id = transaction.execute(status -> reserve(request));
        try {
            return send(id);
        } catch (NubefactRejectedException e) {
            String number = releaseNumber(id, e.getMessage());
            if (e.getCode() == NubefactRejectedException.ALREADY_EXISTS) {
                // Es de otro sistema o de otra base de datos: adoptarlo mezclaría dos ventas
                throw new IllegalStateException("El comprobante " + number
                        + " ya existe en Nubefact. Hay que ajustar el número inicial de la serie");
            }
            throw e;
        } catch (NubefactUnavailableException e) {
            log.warn("Comprobante {} sin confirmar: Nubefact no respondió", id);
            return dto(id);
        }
    }

    private Long reserve(IssueVoucherDto request) {
        if (settings.series(request.type()).isEmpty()) {
            throw new IllegalStateException("Este negocio solo emite boletas");
        }
        PaymentModel payment = paymentRepository.findById(request.paymentId())
                .orElseThrow(() -> new ResourceNotFoundException("No existe el pago " + request.paymentId()));
        if (!"paid".equalsIgnoreCase(payment.getState())) {
            throw new IllegalStateException("Solo se emiten comprobantes de pagos confirmados");
        }
        if (voucherRepository.existsActiveByPaymentId(payment.getId())) {
            throw new IllegalStateException("Este pago ya tiene un comprobante. Revísalo en Comprobantes");
        }

        VoucherModel voucher = VoucherModel.builder().voucherType(request.type()).paymentModel(payment).build();
        buildDocument(voucher);
        CustomerModel customer = request.customerId() == null
                ? payment.getCustomer()
                : customerService.findModelById(request.customerId());
        if (customer != null) customerService.requireVerifiedDocument(customer);
        identifyCustomer(voucher, customer);

        String series = settings.series(request.type());
        voucherRepository.lockSeries(series);
        int next = voucherRepository.findMaxNumberBySeries(series).map(max -> max + 1).orElse(1);
        voucher.setSeries(series);
        voucher.setNumber(String.valueOf(Math.max(next, settings.startNumber(request.type()))));
        return voucherRepository.saveAndFlush(voucher).getId();
    }

    private static void identifyCustomer(VoucherModel voucher, CustomerModel customer) {
        String document = customer == null || customer.getDocumentNumber() == null ? "" : customer.getDocumentNumber().trim();
        String name = customer == null ? "" : join(" ", customer.getName(), customer.getLastname());
        String address = customer == null ? "" : customer.getCompleteAddress() != null && !customer.getCompleteAddress().isBlank()
                ? customer.getCompleteAddress().trim()
                : join(", ", customer.getDistrict(), customer.getProvince(), customer.getDepartament());
        String docType = document.matches("\\d{11}") ? "6" : document.matches("\\d{8}") ? "1" : UNIDENTIFIED;

        if (voucher.getVoucherType() == VoucherType.INVOICE) {
            if (!docType.equals("6")) throw new IllegalArgumentException("Para emitir una factura el cliente debe tener RUC");
            if (address.isBlank()) throw new IllegalArgumentException("Para emitir una factura el cliente debe tener dirección");
        } else if (docType.equals(UNIDENTIFIED) && BigDecimal.valueOf(voucher.getTotal()).compareTo(IDENTIFICATION_THRESHOLD) >= 0) {
            throw new IllegalArgumentException("Desde S/ 700 la boleta debe identificar al cliente con su DNI o RUC");
        }

        voucher.setCustomerDocType(docType);
        voucher.setCustomerDocument(docType.equals(UNIDENTIFIED) ? null : document);
        voucher.setCustomerName(name.isBlank() ? null : cut(name, 100));
        voucher.setCustomerAddress(address.isBlank() ? null : cut(address, 100));
        String email = customer == null ? null : customer.getEmail();
        voucher.setCustomerEmail(email != null && email.contains("@") ? email.trim() : null);
    }

    /** Calcula el detalle con la fecha y la tasa de hoy, y deja los importes en el comprobante. */
    private NubefactDocument.NubefactDocumentBuilder buildDocument(VoucherModel voucher) {
        PaymentModel payment = voucher.getPaymentModel();
        IgvPlan plan = settings.igvPlan();
        BigDecimal rate = settings.igvRate();
        BigDecimal factor = BigDecimal.ONE.add(rate.movePointLeft(2));

        List<NubefactDocument.Item> items = OrderPricing.chargedLines(payment.getOrder().getProductOrders()).stream()
                .map(charged -> {
                    // Los precios de la carta ya incluyen IGV
                    BigDecimal total = charged.total().setScale(2, RoundingMode.HALF_UP);
                    BigDecimal subtotal = total.divide(factor, 2, RoundingMode.HALF_UP);
                    return NubefactDocument.Item.builder()
                            .unit("NIU")
                            .code(String.valueOf(charged.line().getProduct().getId()))
                            .description(cut(charged.line().getProduct().getName(), 250))
                            .quantity(charged.quantity())
                            .unitValue(charged.unitPrice().divide(factor, 10, RoundingMode.HALF_UP))
                            .unitPrice(charged.unitPrice().setScale(2, RoundingMode.HALF_UP))
                            .subtotal(subtotal)
                            .igvType(plan.nubefactCode())
                            .igv(total.subtract(subtotal))
                            .total(total)
                            .build();
                }).toList();

        BigDecimal total = sum(items, NubefactDocument.Item::total);
        BigDecimal paid = BigDecimal.valueOf(payment.getAmount(), 2);
        if (total.compareTo(paid) != 0 || total.signum() == 0) {
            throw new IllegalStateException("El detalle suma S/ " + total + " pero se cobró S/ " + paid);
        }
        BigDecimal taxable = plan.isTaxed() ? sum(items, NubefactDocument.Item::subtotal) : BigDecimal.ZERO;
        BigDecimal igv = sum(items, NubefactDocument.Item::igv);

        voucher.setIssuedAt(Instant.now());
        voucher.setIgvPercentage(rate.doubleValue());
        voucher.setTotalGravada(taxable.doubleValue());
        voucher.setTotalIgv(igv.doubleValue());
        voucher.setTotal(total.doubleValue());

        return NubefactDocument.builder()
                .operation("generar_comprobante")
                .sunatTransaction(1)
                .issueDate(BusinessTime.today().format(ISSUE_DATE))
                .currency(1)
                // Obligatorio también sin IGV: ahí lo que manda es el tipo de cada línea
                .igvRate(plan.isTaxed() ? rate : IgvPlan.GENERAL_RATE)
                .totalTaxable(plan.isTaxed() ? taxable : null)
                .totalExempt(plan == IgvPlan.EXONERADO ? total : null)
                .totalUnaffected(plan == IgvPlan.INAFECTO ? total : null)
                .totalIgv(plan.isTaxed() ? igv : null)
                .total(total)
                .sendToSunat(true)
                .items(items);
    }

    private VoucherResponseDto send(Long id) {
        NubefactDocument document = transaction.execute(status -> {
            VoucherModel voucher = find(id);
            return buildDocument(voucher)
                    .type(voucher.getVoucherType().getValue())
                    .series(voucher.getSeries())
                    .number(Integer.parseInt(voucher.getNumber()))
                    .customerDocType(voucher.getCustomerDocType())
                    .customerDocument(orDash(voucher.getCustomerDocument()))
                    .customerName(voucher.getCustomerName() == null ? "CLIENTES VARIOS" : voucher.getCustomerName())
                    .customerAddress(orDash(voucher.getCustomerAddress()))
                    .customerEmail(voucher.getCustomerEmail())
                    .sendToCustomer(voucher.getCustomerEmail() != null)
                    .build();
        });
        NubefactReply reply = nubefact.issue(document);
        return update(id, voucher -> applyReply(voucher, reply));
    }

    /** El número rechazado se reutiliza, salvo que ya se haya reservado el siguiente. */
    private String releaseNumber(Long id, String reason) {
        return transaction.execute(status -> {
            VoucherModel voucher = find(id);
            voucherRepository.lockSeries(voucher.getSeries());
            // Mientras se esperaba, otro intento pudo confirmarlo en Nubefact
            entityManager.refresh(voucher);
            if (voucher.getStatus() != VoucherStatus.PENDING) return voucher.getSeries() + "-" + voucher.getNumber();
            int last = voucherRepository.findMaxNumberBySeries(voucher.getSeries()).orElse(0);
            if (Integer.parseInt(voucher.getNumber()) == last) {
                voucherRepository.delete(voucher);
            } else {
                voucher.setStatus(VoucherStatus.REJECTED);
                voucher.setSunatMessage(cut(reason, 500));
            }
            return voucher.getSeries() + "-" + voucher.getNumber();
        });
    }

    private static void applyReply(VoucherModel voucher, NubefactReply reply) {
        voucher.setStatus(reply.voided() ? VoucherStatus.VOIDED
                : reply.accepted() ? VoucherStatus.ACCEPTED
                : reply.rejectedBySunat() ? VoucherStatus.REJECTED
                : VoucherStatus.SENT);
        voucher.setSunatMessage(reply.accepted() ? null : cut(reply.message(), 500));
        voucher.setPdfUrl(orElse(reply.text("enlace_del_pdf"), voucher.getPdfUrl()));
        voucher.setXmlUrl(orElse(reply.text("enlace_del_xml"), voucher.getXmlUrl()));
        voucher.setCdrUrl(orElse(reply.text("enlace_del_cdr"), voucher.getCdrUrl()));
        voucher.setQrCodeString(cut(orElse(reply.text("cadena_para_codigo_qr"), voucher.getQrCodeString()), 1000));
        voucher.setBarCode(cut(orElse(reply.text("codigo_de_barras"), voucher.getBarCode()), 1000));
    }

    // ── Consulta ─────────────────────────────────────────────────────

    @Override
    public VoucherResponseDto refresh(Long id) {
        settings.requireEnabled();
        return refresh(id, true);
    }

    private VoucherResponseDto refresh(Long id, boolean resend) {
        VoucherResponseDto current = dto(id);
        return switch (current.getStatus()) {
            case PENDING -> resolvePending(id, resend);
            case VOIDING -> resolveVoiding(id);
            case SENT, ACCEPTED -> consult(id);
            case REJECTED, VOIDED -> current;
        };
    }

    private VoucherResponseDto consult(Long id) {
        NubefactReply reply = nubefact.operate(reference(id, "consultar_comprobante", null));
        return update(id, voucher -> {
            BigDecimal issued = reply.total();
            if (voucher.getStatus() == VoucherStatus.PENDING && issued != null
                    && issued.compareTo(BigDecimal.valueOf(voucher.getTotal())) != 0) {
                // El número ya era de otra venta: se descarta aquí y el siguiente intento usa el que sigue
                voucher.setStatus(VoucherStatus.REJECTED);
                voucher.setSunatMessage("En Nubefact este número es otro comprobante (S/ " + issued + "). Emite uno nuevo desde Pagos");
                return;
            }
            // Mientras se consultaba, alguien pudo pedir su anulación
            if (voucher.getStatus() == VoucherStatus.VOIDING || voucher.getStatus() == VoucherStatus.VOIDED) return;
            applyReply(voucher, reply);
        });
    }

    private VoucherResponseDto resolvePending(Long id, boolean resend) {
        try {
            return consult(id);
        } catch (NubefactRejectedException e) {
            if (e.getCode() != NubefactRejectedException.NOT_FOUND) throw e;
            if (!resend) return dto(id);
        }
        try {
            return send(id);
        } catch (NubefactRejectedException e) {
            // Otro reintento simultáneo llegó primero
            if (e.getCode() == NubefactRejectedException.ALREADY_EXISTS) return consult(id);
            releaseNumber(id, e.getMessage());
            throw e;
        }
    }

    @Override
    public void refreshWaiting() {
        if (!settings.isEnabled()) return;
        List<Long> waiting = voucherRepository.findTop200ByStatusInAndIssuedAtAfterOrderByIssuedAtDesc(
                List.of(VoucherStatus.PENDING, VoucherStatus.SENT, VoucherStatus.VOIDING),
                Instant.now().minus(REFRESH_WINDOW)).stream().map(VoucherModel::getId).toList();
        for (Long id : waiting) {
            try {
                refresh(id, false);
            } catch (NubefactUnavailableException e) {
                return;
            } catch (RuntimeException e) {
                log.warn("No se pudo actualizar el comprobante {}: {}", id, e.getMessage());
            }
        }
    }

    // ── Anulación ────────────────────────────────────────────────────

    @Override
    public VoucherResponseDto voidVoucher(Long id, String reason) {
        settings.requireEnabled();
        VoucherStatus previous = dto(id).getStatus();
        update(id, voucher -> {
            if (voucher.getStatus() != VoucherStatus.ACCEPTED && voucher.getStatus() != VoucherStatus.SENT) {
                throw new IllegalStateException("Solo se anulan comprobantes emitidos y vigentes");
            }
            voucher.setStatus(VoucherStatus.VOIDING);
            voucher.setVoidReason(reason.trim());
        });
        try {
            NubefactReply reply = nubefact.operate(reference(id, "generar_anulacion", reason.trim()));
            return applyVoidReply(id, reply);
        } catch (NubefactRejectedException e) {
            update(id, voucher -> cancelVoiding(voucher, previous, null));
            throw e;
        } catch (NubefactUnavailableException e) {
            log.warn("Anulación del comprobante {} sin confirmar: Nubefact no respondió", id);
            return dto(id);
        }
    }

    private VoucherResponseDto resolveVoiding(Long id) {
        try {
            return applyVoidReply(id, nubefact.operate(reference(id, "consultar_anulacion", null)));
        } catch (NubefactRejectedException e) {
            if (e.getCode() != NubefactRejectedException.NOT_FOUND) throw e;
            update(id, voucher -> cancelVoiding(voucher, VoucherStatus.SENT, "La anulación no llegó a Nubefact"));
            return consult(id);
        }
    }

    private VoucherResponseDto applyVoidReply(Long id, NubefactReply reply) {
        return update(id, voucher -> {
            if (reply.accepted()) {
                voucher.setStatus(VoucherStatus.VOIDED);
                voucher.setSunatMessage(null);
            } else if (reply.rejectedBySunat()) {
                cancelVoiding(voucher, VoucherStatus.ACCEPTED, "SUNAT no aceptó la anulación: " + reply.message());
            } else {
                voucher.setSunatMessage(cut(reply.message(), 500));
            }
        });
    }

    private static void cancelVoiding(VoucherModel voucher, VoucherStatus status, String message) {
        voucher.setStatus(status);
        voucher.setVoidReason(null);
        voucher.setSunatMessage(cut(message, 500));
    }

    // ── Apoyo ────────────────────────────────────────────────────────

    private VoucherModel find(Long id) {
        return voucherRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("No existe el comprobante " + id));
    }

    private VoucherResponseDto dto(Long id) {
        return transaction.execute(status -> voucherMapper.toDto(find(id)));
    }

    private VoucherResponseDto update(Long id, Consumer<VoucherModel> change) {
        return transaction.execute(status -> {
            VoucherModel voucher = find(id);
            change.accept(voucher);
            return voucherMapper.toDto(voucher);
        });
    }

    private NubefactReference reference(Long id, String operation, String reason) {
        VoucherResponseDto voucher = dto(id);
        return new NubefactReference(operation, voucher.getVoucherType().getValue(), voucher.getSeries(),
                Integer.parseInt(voucher.getNumber()), reason);
    }

    private static BigDecimal sum(List<NubefactDocument.Item> items, java.util.function.Function<NubefactDocument.Item, BigDecimal> field) {
        return items.stream().map(field).reduce(BigDecimal.ZERO.setScale(2), BigDecimal::add);
    }

    private static String join(String separator, String... parts) {
        return Stream.of(parts).filter(part -> part != null && !part.isBlank()).map(String::trim)
                .collect(Collectors.joining(separator));
    }

    private static String cut(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }

    private static String orDash(String value) {
        return value == null ? UNIDENTIFIED : value;
    }

    private static String orElse(String value, String fallback) {
        return value.isBlank() ? fallback : value;
    }
}
