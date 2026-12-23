package team.upao.dev.integrations.culqi.service.impl;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import team.upao.dev.integrations.culqi.client.CulqiProvider;
import team.upao.dev.integrations.culqi.dto.CulqiOrderRequestDto;
import team.upao.dev.integrations.culqi.service.CulqiService;
import team.upao.dev.payments.dto.PaymentRequestDto;
import team.upao.dev.payments.mapper.PaymentMapper;
import team.upao.dev.payments.repository.IPaymentRepository;
import team.upao.dev.payments.service.PaymentService;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class CulqiServiceImpl implements CulqiService {
    private final CulqiProvider culqiProvider;
    private final ObjectMapper objectMapper;
    private final PaymentService paymentService;
    private final PaymentMapper paymentMapper;
    private final IPaymentRepository paymentRepository;

    @Override
    public ResponseEntity<Object> createOrder(CulqiOrderRequestDto request) {
        UUID orderId = UUID.fromString(request.getOrderNumber());
        PaymentService.WalletCharge charge = paymentService.prepareWalletCharge(orderId);
        if (charge.activeOrder() != null) {
            return ResponseEntity.ok(forClient(parse(charge.activeOrder()), orderId));
        }

        request.setAmount(charge.amountInCents());
        request.setOrderNumber(culqiOrderNumber(orderId));

        Map<String, Object> culqiOrder;
        Object rawBody;
        try {
            ResponseEntity<Object> response = culqiProvider.createOrder(request);
            rawBody = response.getBody();
            if (!response.getStatusCode().is2xxSuccessful()) {
                log.warn("Culqi rechazó la orden del pedido {}: {} {}", orderId, response.getStatusCode(), rawBody);
                return gatewayError(rejectionMessage(rawBody));
            }
            culqiOrder = parse(rawBody);
        } catch (Exception e) {
            log.error("Error al comunicarse con Culqi", e);
            return gatewayError("No se pudo comunicar con el proveedor de pagos");
        }

        PaymentRequestDto payment = paymentMapper.toPaymentRequestDto(culqiOrder, rawBody);
        try {
            paymentService.registerWalletCharge(orderId, payment);
        } catch (RuntimeException e) {
            // Sin registro local el pago no se podría conciliar: se anula el QR
            culqiProvider.deleteOrder(payment.getExternalId());
            throw e;
        }
        return ResponseEntity.status(HttpStatus.CREATED).body(forClient(culqiOrder, orderId));
    }

    @Override
    public Optional<Map<String, Object>> syncOrder(String culqiOrderId) throws Exception {
        // Solo se consulta a Culqi por órdenes que creó este sistema
        if (paymentRepository.findOrderIdByExternalId(culqiOrderId).isEmpty()) {
            log.error("Notificación de Culqi sin cobro asociado: {}", culqiOrderId);
            return Optional.empty();
        }

        ResponseEntity<Object> response = culqiProvider.getOrder(culqiOrderId);
        if (!response.getStatusCode().is2xxSuccessful()) {
            throw new IllegalStateException("Culqi respondió " + response.getStatusCode() + " al consultar " + culqiOrderId);
        }

        Map<String, Object> culqiOrder = parse(response.getBody());
        PaymentRequestDto payment = paymentMapper.toPaymentRequestDto(culqiOrder, response.getBody());
        if (!culqiOrderId.equals(payment.getExternalId())) {
            throw new IllegalStateException("Culqi devolvió una orden distinta a " + culqiOrderId);
        }

        return paymentService.applyWalletState(payment).map(orderId -> forClient(culqiOrder, orderId));
    }

    /** Culqi exige un número único de hasta 36 caracteres y un pedido puede necesitar varios QR. */
    private static String culqiOrderNumber(UUID orderId) {
        return orderId.toString().replace("-", "") + UUID.randomUUID().toString().substring(0, 4);
    }

    /** El frontend identifica la orden por el id del pedido, no por el número enviado a Culqi. */
    private static Map<String, Object> forClient(Map<String, Object> culqiOrder, UUID orderId) {
        culqiOrder.put("order_number", orderId.toString());
        return culqiOrder;
    }

    private Map<String, Object> parse(Object body) {
        try {
            return objectMapper.readValue(String.valueOf(body), new TypeReference<>() {});
        } catch (Exception e) {
            throw new IllegalStateException("Respuesta de Culqi no reconocida", e);
        }
    }

    private String rejectionMessage(Object rawBody) {
        try {
            Map<String, Object> error = parse(rawBody);
            Object message = error.getOrDefault("user_message", error.get("merchant_message"));
            if (message != null) return "Culqi: " + message;
        } catch (IllegalStateException e) {
            log.debug("El error de Culqi no es JSON", e);
        }
        return "El proveedor de pagos rechazó la operación";
    }

    private static ResponseEntity<Object> gatewayError(String message) {
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY).body(Map.of("message", message));
    }
}
