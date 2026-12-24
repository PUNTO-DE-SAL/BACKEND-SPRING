package team.upao.dev.integrations.factiliza.service.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import team.upao.dev.integrations.factiliza.client.FactilizaClient;
import team.upao.dev.integrations.factiliza.dto.DniResponseDto;
import team.upao.dev.integrations.factiliza.dto.RucResponseDto;
import team.upao.dev.integrations.factiliza.service.FactilizaService;

import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Cada consulta se paga: las respuestas encontradas se recuerdan en memoria para no repetirlas. */
@Service
@RequiredArgsConstructor
public class FactilizaServiceImpl implements FactilizaService {
    private static final Duration REMEMBERED = Duration.ofHours(12);
    private static final int MAX_REMEMBERED = 500;

    private record Answer(Object response, Instant expiresAt) {}

    private final FactilizaClient factilizaClient;
    private final Map<String, Answer> answers = Collections.synchronizedMap(new LinkedHashMap<>() {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Answer> eldest) {
            return size() > MAX_REMEMBERED;
        }
    });

    @Override
    public DniResponseDto consultarDni(String dni) {
        if (remembered(dni) instanceof DniResponseDto known) return known;
        DniResponseDto response = factilizaClient.consultaDni(dni);
        if (response != null && response.isSuccess() && response.getData() != null) remember(dni, response);
        return response;
    }

    @Override
    public RucResponseDto consultarRuc(String ruc) {
        if (remembered(ruc) instanceof RucResponseDto known) return known;
        RucResponseDto response = factilizaClient.consultaRuc(ruc);
        if (response != null && response.isSuccess() && response.getData() != null) remember(ruc, response);
        return response;
    }

    @Override
    public boolean wasConsulted(String document) {
        return remembered(document) != null;
    }

    private Object remembered(String document) {
        Answer answer = answers.get(document);
        return answer == null || answer.expiresAt().isBefore(Instant.now()) ? null : answer.response();
    }

    private void remember(String document, Object response) {
        answers.put(document, new Answer(response, Instant.now().plus(REMEMBERED)));
    }
}
