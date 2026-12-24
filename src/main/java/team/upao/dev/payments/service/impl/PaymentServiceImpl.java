package team.upao.dev.payments.service.impl;

import team.upao.dev.payments.dto.PaymentFilterDto;
import team.upao.dev.common.utils.BusinessTime;
import team.upao.dev.common.utils.SearchText;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import team.upao.dev.common.dto.PaginationRequestDto;
import team.upao.dev.common.dto.PaginationResponseDto;
import team.upao.dev.common.utils.AfterCommit;
import team.upao.dev.common.utils.PaginationUtils;
import team.upao.dev.customers.model.CustomerModel;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import team.upao.dev.payments.dto.PaymentVoucherDto;
import team.upao.dev.shifts.repository.IShiftRepository;
import team.upao.dev.vouchers.model.VoucherModel;
import team.upao.dev.customers.service.CustomerService;
import team.upao.dev.exceptions.ResourceNotFoundException;
import team.upao.dev.integrations.culqi.client.CulqiProvider;
import team.upao.dev.orders.enums.OrderStatus;
import team.upao.dev.orders.model.OrderModel;
import team.upao.dev.orders.service.OrderService;
import team.upao.dev.payments.dto.PaymentRequestDto;
import team.upao.dev.payments.dto.PaymentResponseDto;
import team.upao.dev.payments.enums.PaymentType;
import team.upao.dev.payments.mapper.PaymentMapper;
import team.upao.dev.payments.model.PaymentModel;
import team.upao.dev.payments.repository.IPaymentRepository;
import team.upao.dev.payments.service.PaymentService;
import team.upao.dev.vouchers.repository.IVoucherRepository;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

@Slf4j
@Service
@RequiredArgsConstructor
public class PaymentServiceImpl implements PaymentService {
    private final OrderService orderService;
    private final CustomerService customerService;
    private final IPaymentRepository paymentRepository;
    private final PaymentMapper paymentMapper;
    private final IVoucherRepository voucherRepository;
    private final IShiftRepository shiftRepository;

    private final CulqiProvider culqiProvider;

    private static final String PAID = "paid";
    private static final String PENDING = "pending";
    private static final String CULQI = "culqi";
    private static final int WALLET_MIN_CENTS = 600;
    private static final int WALLET_MAX_CENTS = 50_000;

    @Override
    @Transactional
    public PaymentResponseDto create(PaymentRequestDto request) {
        if (request.getPaymentType() == PaymentType.MOBILE_WALLET) {
            throw new IllegalArgumentException("Los cobros con el QR de Culqi se registran a través de Culqi");
        }

        // El turno queda bloqueado hasta guardar el pago: si alguien lo cierra a la vez, este efectivo ya cuenta
        if (request.getPaymentType() == PaymentType.CASH && shiftRepository.lockOpen().isEmpty()) {
            throw new IllegalStateException("No hay un turno de caja abierto: ábrelo en Turnos para cobrar en efectivo");
        }

        OrderModel order = orderService.findModelByIdForUpdate(request.getOrderId());
        PaymentModel payment = payableRecord(order);
        cancelPendingWalletCharge(payment);

        Instant now = Instant.now();
        payment.setProvider("system");
        payment.setExternalId(request.getPaymentType().name().toLowerCase() + "-" + UUID.randomUUID());
        payment.setAmount(totalInCents(order));
        payment.setCurrencyCode("PEN");
        payment.setDescription(describe(request, order));
        payment.setOrder(order);
        payment.setCustomer(findCustomer(request.getCustomerId(), order));
        // El de la separación viene solo con su nombre: su documento se exige recién en el comprobante
        if (request.getCustomerId() != null && payment.getCustomer() != null) {
            customerService.requireVerifiedDocument(payment.getCustomer());
        }
        payment.setPaymentType(request.getPaymentType());
        payment.setState(PAID);
        payment.setTotalFee(null);
        payment.setNetAmount(null);
        payment.setQr("");
        payment.setUrlPe("");
        payment.setCreationDate(now);
        payment.setExpirationDate(now);
        payment.setUpdatedAt(now);
        payment.setPaidAt(now);
        payment.setRawResponse("");

        PaymentModel saved = paymentRepository.save(payment);
        orderService.markAsPaid(order);
        return paymentMapper.toDto(saved);
    }

    @Override
    @Transactional
    public WalletCharge prepareWalletCharge(UUID orderId) {
        OrderModel order = orderService.findModelByIdForUpdate(orderId);
        PaymentModel existing = payableRecord(order);

        int amount = totalInCents(order);
        if (amount < WALLET_MIN_CENTS || amount > WALLET_MAX_CENTS) {
            throw new IllegalArgumentException("Las billeteras digitales aceptan montos entre S/ 6.00 y S/ 500.00");
        }

        boolean reusable = CULQI.equalsIgnoreCase(existing.getProvider())
                && PENDING.equalsIgnoreCase(existing.getState())
                && existing.getAmount() == amount
                && existing.getExpirationDate().isAfter(Instant.now());
        return new WalletCharge(amount, reusable ? existing.getRawResponse() : null);
    }

    @Override
    @Transactional
    public void registerWalletCharge(UUID orderId, PaymentRequestDto culqiOrder) {
        OrderModel order = orderService.findModelByIdForUpdate(orderId);
        PaymentModel payment = payableRecord(order);
        cancelPendingWalletCharge(payment);

        Instant now = Instant.now();
        payment.setProvider(CULQI);
        payment.setExternalId(culqiOrder.getExternalId());
        payment.setAmount(culqiOrder.getAmount());
        payment.setCurrencyCode(culqiOrder.getCurrencyCode());
        payment.setDescription(describe(culqiOrder, order));
        payment.setOrder(order);
        payment.setCustomer(findCustomer(culqiOrder.getCustomerId(), order));
        payment.setPaymentType(PaymentType.MOBILE_WALLET);
        payment.setState(culqiOrder.getState());
        payment.setTotalFee(culqiOrder.getTotalFee());
        payment.setNetAmount(culqiOrder.getNetAmount());
        payment.setQr(culqiOrder.getQr());
        payment.setUrlPe(culqiOrder.getUrlPe());
        payment.setCreationDate(orElse(culqiOrder.getCreationDate(), now));
        payment.setExpirationDate(orElse(culqiOrder.getExpirationDate(), now));
        payment.setUpdatedAt(orElse(culqiOrder.getUpdatedAt(), now));
        payment.setPaidAt(null);
        payment.setRawResponse(culqiOrder.getRawResponse());
        paymentRepository.save(payment);
    }

    @Override
    @Transactional
    public Optional<UUID> applyWalletState(PaymentRequestDto culqiOrder) {
        Optional<UUID> orderId = paymentRepository.findOrderIdByExternalId(culqiOrder.getExternalId());
        if (orderId.isEmpty()) return Optional.empty();

        OrderModel order = orderService.findModelByIdForUpdate(orderId.get());
        PaymentModel payment = paymentRepository.findByOrderId(orderId.get()).orElse(null);
        // Mientras se esperaba el bloqueo, el cobro pudo reemplazarse por otro
        if (payment == null || !culqiOrder.getExternalId().equals(payment.getExternalId())) {
            log.error("Culqi informa {} para {}, pero el pedido {} ya usa otro cobro",
                    culqiOrder.getState(), culqiOrder.getExternalId(), orderId.get());
            return Optional.empty();
        }
        // Las notificaciones pueden llegar repetidas
        if (PAID.equals(payment.getState())) return orderId;

        boolean paid = PAID.equalsIgnoreCase(culqiOrder.getState());
        payment.setState(paid ? PAID : culqiOrder.getState());
        payment.setAmount(orElse(culqiOrder.getAmount(), payment.getAmount()));
        payment.setTotalFee(orElse(culqiOrder.getTotalFee(), payment.getTotalFee()));
        payment.setNetAmount(orElse(culqiOrder.getNetAmount(), payment.getNetAmount()));
        payment.setUpdatedAt(orElse(culqiOrder.getUpdatedAt(), Instant.now()));
        payment.setRawResponse(orElse(culqiOrder.getRawResponse(), payment.getRawResponse()));
        if (paid) payment.setPaidAt(orElse(culqiOrder.getPaidAt(), Instant.now()));
        paymentRepository.save(payment);

        if (paid) {
            if (order.getOrderStatus() == OrderStatus.CANCELLED || payment.getAmount() < totalInCents(order)) {
                log.error("Pago {} por {} céntimos registrado, pero el pedido {} está {} con total {}: revisar manualmente",
                        payment.getExternalId(), payment.getAmount(), order.getId(), order.getOrderStatus(), order.getTotalPrice());
            } else {
                orderService.markAsPaid(order);
            }
        }
        return orderId;
    }

    /** Registro de cobro del pedido: el existente si no llegó a pagarse, o uno nuevo. */
    private PaymentModel payableRecord(OrderModel order) {
        if (Boolean.TRUE.equals(order.getPaid())) {
            throw new IllegalStateException("El pedido ya está pagado");
        }
        if (order.getOrderStatus() != OrderStatus.DELIVERED) {
            throw new IllegalStateException("Solo se cobran pedidos entregados; este está " + order.getOrderStatus().getLabel());
        }
        PaymentModel payment = paymentRepository.findByOrderId(order.getId()).orElseGet(PaymentModel::new);
        if (PAID.equalsIgnoreCase(payment.getState())) {
            throw new IllegalStateException("El pedido ya tiene un pago registrado");
        }
        return payment;
    }

    /** Anula en Culqi el QR que se va a reemplazar, para que no se pague dos veces. */
    private void cancelPendingWalletCharge(PaymentModel payment) {
        if (!CULQI.equalsIgnoreCase(payment.getProvider()) || !PENDING.equalsIgnoreCase(payment.getState())) return;

        String externalId = payment.getExternalId();
        AfterCommit.run(() -> CompletableFuture.runAsync(() -> culqiProvider.deleteOrder(externalId)));
    }

    /** El elegido al cobrar o, si no se eligió, el de la separación. */
    private CustomerModel findCustomer(Long customerId, OrderModel order) {
        // Las versiones anteriores del frontend envían 0 cuando no hay cliente
        if (customerId != null && customerId != 0) return customerService.findModelById(customerId);
        return order.getSeparacion() == null ? null : order.getSeparacion().getCustomer();
    }

    private static int totalInCents(OrderModel order) {
        return BigDecimal.valueOf(order.getTotalPrice())
                .movePointRight(2)
                .setScale(0, RoundingMode.HALF_UP)
                .intValueExact();
    }

    private static String describe(PaymentRequestDto request, OrderModel order) {
        return request.getDescription() == null || request.getDescription().isBlank()
                ? "Orden " + order.getId()
                : request.getDescription();
    }

    private static <T> T orElse(T value, T fallback) {
        return value != null ? value : fallback;
    }

    @Override
    @Transactional(readOnly = true)
    public PaymentResponseDto findById(Long id) {
        PaymentModel paymentModel = paymentRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Payment not found with id: " + id));
        return withVouchers(List.of(paymentMapper.toDto(paymentModel))).getFirst();
    }

    @Override
    public PaymentModel findModelById(Long id) {
        return paymentRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Payment not found with id: " + id));
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<PaymentResponseDto> findByOrderId(UUID orderId) {
        return paymentRepository.findByOrderId(orderId)
                .map(payment -> withVouchers(List.of(paymentMapper.toDto(payment))).getFirst());
    }

    private List<PaymentResponseDto> withVouchers(List<PaymentResponseDto> payments) {
        if (payments.isEmpty()) return payments;
        Map<Long, VoucherModel> latest = voucherRepository.findLatestByPaymentIds(payments.stream().map(PaymentResponseDto::getId).toList())
                .stream().collect(Collectors.toMap(voucher -> voucher.getPaymentModel().getId(), Function.identity()));
        payments.forEach(payment -> {
            VoucherModel voucher = latest.get(payment.getId());
            if (voucher != null) payment.setVoucher(PaymentVoucherDto.of(voucher));
        });
        return payments;
    }

    @Override
    @Transactional(readOnly = true)
    public PaginationResponseDto<PaymentResponseDto> findAll(PaginationRequestDto paginationRequestDto, PaymentFilterDto filter) {
        final Pageable pageable = PaginationUtils.getPageable(paginationRequestDto);
        final Page<PaymentModel> entities = paymentRepository.search(filter.status(), filter.paymentType(),
                Boolean.TRUE.equals(filter.withoutVoucher()), Objects.requireNonNullElse(filter.tableNumber(), "").trim(),
                BusinessTime.filterStart(filter.from()), BusinessTime.filterEnd(filter.to()),
                SearchText.id(filter.q()), SearchText.containsUnlessShortNumber(filter.q()), pageable);

        final List<PaymentResponseDto> dtos = withVouchers(paymentMapper.toDto(entities.getContent()));
        // La respuesta de la pasarela solo hace falta en el detalle
        dtos.forEach(payment -> payment.setRawResponse(null));
        return PaginationResponseDto.<PaymentResponseDto>builder()
                .content(dtos)
                .totalPages(entities.getTotalPages())
                .totalElements(entities.getTotalElements())
                .page(entities.getNumber() + 1)
                .size(entities.getSize())
                .empty(entities.isEmpty())
                .build();
    }

    @Override
    @Transactional
    public PaymentResponseDto update(Long id, PaymentRequestDto dto) {
        PaymentModel existing = findModelById(id);
        if (dto.getAmount() != null) existing.setAmount(dto.getAmount());
        if (dto.getProvider() != null) existing.setProvider(dto.getProvider());
        return paymentMapper.toDto(paymentRepository.save(existing));
    }

    @Override
    @Transactional
    public String delete(Long id) {
        PaymentModel payment = findModelById(id);
        OrderModel order = orderService.findModelByIdForUpdate(payment.getOrder().getId());
        if (voucherRepository.existsActiveByPaymentId(id)) {
            throw new IllegalStateException("El pago tiene un comprobante vigente: anúlalo antes de eliminar el pago");
        }
        if (payment.getPaymentType() == PaymentType.CASH && payment.getPaidAt() != null
                && shiftRepository.existsClosedAt(payment.getPaidAt())) {
            throw new IllegalStateException("Este efectivo ya se contó en un turno cerrado: el pago no se puede eliminar");
        }
        paymentRepository.delete(payment);
        // Sin su pago, el pedido vuelve a quedar por cobrar
        if (PAID.equalsIgnoreCase(payment.getState()) && order.getOrderStatus() == OrderStatus.PAID) {
            orderService.revertPayment(order);
        }
        return "Payment with id " + id + " deleted successfully";
    }
}
