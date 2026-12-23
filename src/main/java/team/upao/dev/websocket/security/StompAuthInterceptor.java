package team.upao.dev.websocket.security;

import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessageDeliveryException;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.stereotype.Component;
import team.upao.dev.auth.jwt.TokenAuthenticator;

/**
 * Exige un access token al conectar y evita que un cliente publique directo en
 * los topics: solo el servidor emite eventos en /topic.
 */
@Component
@RequiredArgsConstructor
public class StompAuthInterceptor implements ChannelInterceptor {
    private final TokenAuthenticator tokenAuthenticator;

    @Override
    public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor == null || accessor.getCommand() == null) return message;

        StompCommand command = accessor.getCommand();
        if (command == StompCommand.CONNECT || command == StompCommand.STOMP) {
            accessor.setUser(tokenAuthenticator
                    .authenticate(accessor.getFirstNativeHeader(HttpHeaders.AUTHORIZATION))
                    .orElseThrow(() -> new MessageDeliveryException(message, "No autorizado")));
        } else if (command == StompCommand.SEND || command == StompCommand.SUBSCRIBE) {
            String destination = accessor.getDestination();
            boolean allowed = accessor.getUser() != null && destination != null
                    && (command == StompCommand.SUBSCRIBE || destination.startsWith("/app/"));
            if (!allowed) throw new MessageDeliveryException(message, "Destino no permitido");
        }
        return message;
    }
}
