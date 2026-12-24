package team.upao.dev.integrations.culqi.client;

import org.springframework.http.ResponseEntity;
import team.upao.dev.integrations.culqi.dto.CulqiOrderRequestDto;

public interface CulqiProvider {
    ResponseEntity<Object> createOrder(CulqiOrderRequestDto orderRequest) throws Exception;

    /** Consulta el estado real de una orden con la llave secreta. */
    ResponseEntity<Object> getOrder(String culqiOrderId) throws Exception;

    /** Anula una orden pendiente. Si Culqi la rechaza solo queda registrado en el log. */
    void deleteOrder(String culqiOrderId);
}
