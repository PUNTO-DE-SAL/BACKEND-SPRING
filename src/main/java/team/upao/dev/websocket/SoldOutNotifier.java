package team.upao.dev.websocket;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;
import team.upao.dev.common.utils.AfterCommit;
import team.upao.dev.websocket.dto.WsProductEvent;

/** Avisa que alguien cambió el stock o las porciones a mano. Los pedidos y separaciones ya emiten su propio evento. */
@Slf4j
@Component
@RequiredArgsConstructor
public class SoldOutNotifier {
    private final SimpMessagingTemplate messagingTemplate;

    public void changed() {
        WsProductEvent event = WsProductEvent.builder().type("SOLD_OUT_CHANGED").build();
        AfterCommit.run(() -> {
            try {
                messagingTemplate.convertAndSend("/topic/products", event);
            } catch (Exception e) {
                log.warn("No se pudo avisar el cambio de agotados: {}", e.getMessage());
            }
        });
    }
}
