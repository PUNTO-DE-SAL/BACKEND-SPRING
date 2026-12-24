package team.upao.dev.integrations.culqi.service;

import org.springframework.http.ResponseEntity;
import team.upao.dev.integrations.culqi.dto.CulqiOrderRequestDto;

import java.util.Map;
import java.util.Optional;

public interface CulqiService {
    ResponseEntity<Object> createOrder(CulqiOrderRequestDto orderRequest);

    /**
     * Consulta en Culqi la orden indicada y actualiza el cobro con lo que responda.
     * @return la orden según Culqi, o vacío si no corresponde a ningún cobro del sistema
     */
    Optional<Map<String, Object>> syncOrder(String culqiOrderId) throws Exception;
}
