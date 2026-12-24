package team.upao.dev.common.utils;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import team.upao.dev.common.dto.PaginationRequestDto;

@NoArgsConstructor(access = AccessLevel.PRIVATE)
public class PaginationUtils {
    /** El catálogo y el inventario se piden enteros, hasta este tope. */
    public static final int MAX_LIMIT = 500;

    /** Rechaza páginas y orden no admitidos; con valores iguales desempata por id, para no repetir filas entre páginas. */
    public static Pageable getPageable(PaginationRequestDto request) {
        int page = request.getPage() != null ? Math.max(request.getPage() - 1, 0) : 0;
        int limit = request.getLimit() != null ? request.getLimit() : 10;
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new IllegalArgumentException("El límite por página debe estar entre 1 y " + MAX_LIMIT);
        }
        String field = request.getSortField() != null ? request.getSortField() : "id";
        // Solo campos propios del listado: con puntos se podría ordenar por datos de otras tablas
        if (!field.matches("[A-Za-z][A-Za-z0-9]*")) {
            throw new IllegalArgumentException("Campo de orden no válido");
        }
        Sort.Direction direction = request.getDirection() != null ? request.getDirection() : Sort.Direction.ASC;
        Sort sort = Sort.by(direction, field);
        return PageRequest.of(page, limit, field.equals("id") ? sort : sort.and(Sort.by(direction, "id")));
    }
}
