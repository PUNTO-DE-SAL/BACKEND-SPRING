package team.upao.dev.payments.service;

import team.upao.dev.payments.dto.PaymentFilterDto;
import team.upao.dev.common.dto.PaginationRequestDto;
import team.upao.dev.common.dto.PaginationResponseDto;
import team.upao.dev.payments.dto.PaymentRequestDto;
import team.upao.dev.payments.dto.PaymentResponseDto;
import team.upao.dev.payments.enums.PaymentType;
import team.upao.dev.payments.model.PaymentModel;

import java.util.Optional;
import java.util.UUID;

public interface PaymentService {
    /**
     * @param amountInCents total del pedido según la base de datos
     * @param activeOrder   respuesta de Culqi de un QR vigente que se puede reutilizar, o null
     */
    record WalletCharge(int amountInCents, String activeOrder) {}

    /** Registra un cobro en efectivo o por Yape o Plin directo, ya recibido, y marca el pedido como pagado. */
    PaymentResponseDto create(PaymentRequestDto paymentRequestDto);

    /** Valida que el pedido se pueda cobrar con billetera y calcula el monto. */
    WalletCharge prepareWalletCharge(UUID orderId);

    /** Guarda como pendiente el cobro recién creado en Culqi. */
    void registerWalletCharge(UUID orderId, PaymentRequestDto culqiOrder);

    /**
     * Aplica el estado de una orden ya verificada contra Culqi y, si está pagada,
     * marca el pedido como pagado.
     * @return id del pedido, o vacío si no corresponde a ningún cobro vigente
     */
    Optional<UUID> applyWalletState(PaymentRequestDto culqiOrder);

    PaymentResponseDto findById(Long id);
    PaymentModel findModelById(Long id);
    Optional<PaymentResponseDto> findByOrderId(UUID orderId);
    PaginationResponseDto<PaymentResponseDto> findAll(PaginationRequestDto paginationRequestDto, PaymentFilterDto filter);
    PaymentResponseDto update(Long id, PaymentRequestDto paymentResponseDto);
    String delete(Long id);
}
