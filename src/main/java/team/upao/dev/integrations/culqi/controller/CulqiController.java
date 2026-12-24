package team.upao.dev.integrations.culqi.controller;

import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.validation.annotation.Validated;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import team.upao.dev.integrations.culqi.dto.CulqiOrderRequestDto;
import team.upao.dev.integrations.culqi.service.CulqiService;
import team.upao.dev.integrations.culqi.webhook.CulqiWebhookHandler;

import java.util.Map;

@Slf4j
@RestController
@ConditionalOnProperty("app.culqi.enabled")
@RequestMapping("/payments/culqi")
@RequiredArgsConstructor
@Validated
@Tag(name = "Pagos Culqi", description = "API para procesar pagos con Culqi (Yape y otras billeteras digitales)")
public class CulqiController {
    private final CulqiService culqiService;
    private final SimpMessagingTemplate messagingTemplate;
    private final CulqiWebhookHandler culqiWebhookHandler;

    @PostMapping("/createOrder")
    @PreAuthorize("hasAnyRole('CAJERO','GERENTE','ADMINISTRADOR')")
    public ResponseEntity<Object> createOrder(@RequestBody @Valid CulqiOrderRequestDto orderRequest) throws Exception {
        return culqiService.createOrder(orderRequest);
    }

    @PostMapping("/confirmOrder/{orderId}")
    @PreAuthorize("hasAnyRole('CAJERO','GERENTE','ADMINISTRADOR')")
    public ResponseEntity<Object> confirmOrder(@PathVariable String orderId) throws Exception {
        return ResponseEntity.status(HttpStatus.NOT_IMPLEMENTED).body("Implementar confirmOrder en CulqiProvider");
    }

    /**
     * Ruta pública: el contenido recibido solo se usa para saber qué orden consultar.
     * El estado que se guarda y se difunde es siempre el que responde Culqi.
     */
    @PostMapping("/webhook")
    public ResponseEntity<Void> webhook(HttpServletRequest request) {
        try {
            String rawBody = culqiWebhookHandler.readRequestBody(request);
            Object payload = culqiWebhookHandler.parseIncomingPayload(rawBody, request);
            Object data = culqiWebhookHandler.extractDataField(payload, rawBody);

            if (!(data instanceof Map<?, ?> order) || !(order.get("id") instanceof String culqiOrderId)) {
                log.warn("Webhook de Culqi sin id de orden");
                return ResponseEntity.badRequest().build();
            }

            culqiService.syncOrder(culqiOrderId)
                    .ifPresent(verified -> messagingTemplate.convertAndSend("/topic/culqi-order", (Object) verified));
            return ResponseEntity.ok().build();
        } catch (Exception e) {
            // Un código de error hace que Culqi reintente la notificación
            log.error("Error procesando webhook de Culqi", e);
            return ResponseEntity.status(HttpStatus.BAD_GATEWAY).build();
        }
    }
}
