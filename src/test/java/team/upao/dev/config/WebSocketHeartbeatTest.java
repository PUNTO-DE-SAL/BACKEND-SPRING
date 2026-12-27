package team.upao.dev.config;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.util.TestPropertyValues;
import org.springframework.context.annotation.AnnotatedBeanDefinitionReader;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.converter.MessageConverter;
import org.springframework.messaging.converter.StringMessageConverter;
import org.springframework.messaging.simp.SimpMessageHeaderAccessor;
import org.springframework.messaging.simp.SimpMessageType;
import org.springframework.messaging.simp.broker.SimpleBrokerMessageHandler;
import org.springframework.messaging.support.AbstractSubscribableChannel;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.mock.web.MockServletContext;
import org.springframework.web.context.support.GenericWebApplicationContext;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;
import team.upao.dev.auth.jwt.TokenAuthenticator;
import team.upao.dev.websocket.security.StompAuthInterceptor;

import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/** Sin estas señales, una red que deja de responder parece conectada para siempre. */
class WebSocketHeartbeatTest {

    @Test
    void elServidorDaSenalesPeriodicasYNoLasExigeAlCliente() throws Exception {
        try (var context = new GenericWebApplicationContext(new MockServletContext())) {
            new AnnotatedBeanDefinitionReader(context); // Activa @Autowired y @Configuration
            TestPropertyValues.of("app.cors.allowed-origins=http://localhost:4200").applyTo(context);
            context.registerBean(StompAuthInterceptor.class,
                    () -> new StompAuthInterceptor(mock(TokenAuthenticator.class)));
            context.registerBean(WebSocketConfig.class);
            context.registerBean(BootConverters.class);
            context.refresh();

            var broker = context.getBean(SimpleBrokerMessageHandler.class);
            assertThat(broker.getHeartbeatValue()).containsExactly(10_000, 0);

            BlockingQueue<Message<?>> sent = new LinkedBlockingQueue<>();
            context.getBean("clientOutboundChannel", AbstractSubscribableChannel.class).subscribe(sent::add);
            context.getBean("clientInboundChannel", MessageChannel.class).send(connect());

            assertThat(typeOf(sent.poll(5, TimeUnit.SECONDS))).isEqualTo(SimpMessageType.CONNECT_ACK);
            // La primera señal llega sola, sin que el cliente envíe nada más
            assertThat(typeOf(sent.poll(25, TimeUnit.SECONDS))).isEqualTo(SimpMessageType.HEARTBEAT);
        }
    }

    /** En la aplicación los conversores los agrega Spring Boot. */
    static class BootConverters implements WebSocketMessageBrokerConfigurer {
        @Override
        public boolean configureMessageConverters(List<MessageConverter> converters) {
            converters.add(new StringMessageConverter());
            return false;
        }
    }

    private static Message<byte[]> connect() {
        var headers = SimpMessageHeaderAccessor.create(SimpMessageType.CONNECT);
        headers.setSessionId("cocina");
        headers.setHeader(SimpMessageHeaderAccessor.HEART_BEAT_HEADER, new long[]{0, 10_000});
        return MessageBuilder.createMessage(new byte[0], headers.getMessageHeaders());
    }

    private static SimpMessageType typeOf(Message<?> message) {
        return message == null ? null : SimpMessageHeaderAccessor.getMessageType(message.getHeaders());
    }
}
