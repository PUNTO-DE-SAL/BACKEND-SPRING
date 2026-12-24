package team.upao.dev.exceptions;


import org.hibernate.query.sqm.UnknownPathException;
import org.springframework.data.core.PropertyReferenceException;
import org.springframework.dao.InvalidDataAccessApiUsageException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.dao.PessimisticLockingFailureException;
import team.upao.dev.integrations.factiliza.exception.FactilizaClientException;
import lombok.*;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.validation.FieldError;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import software.amazon.awssdk.services.s3.model.S3Exception;

import java.time.LocalDateTime;
import java.util.*;

@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    @ExceptionHandler(ResourceNotFoundException.class)
    public ResponseEntity<ApiError> handleResourceNotFoundException(ResourceNotFoundException ex, WebRequest request) {
        return buildResponseEntity(new ApiError(HttpStatus.NOT_FOUND, ex.getMessage(), request.getDescription(false)));
    }

    @ExceptionHandler(DuplicateResourceException.class)
    public ResponseEntity<ApiError> handleDuplicateResourceException(DuplicateResourceException ex, WebRequest request) {
        return buildResponseEntity(new ApiError(HttpStatus.CONFLICT, ex.getMessage(), request.getDescription(false)));
    }

    @ExceptionHandler(TooManyAttemptsException.class)
    public ResponseEntity<ApiError> handleTooManyAttempts(TooManyAttemptsException ex, WebRequest request) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                .header(HttpHeaders.RETRY_AFTER, String.valueOf(ex.getRetryAfterSeconds()))
                .body(new ApiError(HttpStatus.TOO_MANY_REQUESTS, ex.getMessage(), request.getDescription(false)));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiError> handlerArgumentException(IllegalArgumentException ex, WebRequest request) {
        return buildResponseEntity(new ApiError(HttpStatus.BAD_REQUEST, ex.getMessage(), request.getDescription(false)));
    }

    @ExceptionHandler(RuntimeException.class)
    public ResponseEntity<ApiError> handlerRuntimeException(RuntimeException ex, WebRequest request) {
        return unexpected(ex, request);
    }

    @ExceptionHandler(DataAccessException.class)
    public ResponseEntity<ApiError> handleDatabaseException(DataAccessException ex, WebRequest request) {
        return unexpected(ex, request);
    }

    /** Otra operación retiene el registro o la base tardó demasiado: se puede reintentar. */
    @ExceptionHandler({PessimisticLockingFailureException.class, QueryTimeoutException.class})
    public ResponseEntity<ApiError> handleBusy(DataAccessException ex, WebRequest request) {
        log.warn("Registro ocupado en {}: {}", request.getDescription(false), ex.getMostSpecificCause().getMessage());
        return buildResponseEntity(new ApiError(HttpStatus.CONFLICT, "Otra persona está usando este registro. Inténtalo de nuevo", request.getDescription(false)));
    }

    /** Ordenar por un campo que no existe es un error de la petición. */
    @ExceptionHandler({PropertyReferenceException.class, InvalidDataAccessApiUsageException.class})
    public ResponseEntity<ApiError> handleInvalidSort(RuntimeException ex, WebRequest request) {
        for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
            if (cause instanceof PropertyReferenceException || cause instanceof UnknownPathException) {
                return buildResponseEntity(new ApiError(HttpStatus.BAD_REQUEST, "Campo de orden no válido", request.getDescription(false)));
            }
        }
        return unexpected(ex, request);
    }

    @ExceptionHandler(FactilizaClientException.class)
    public ResponseEntity<ApiError> handleFactiliza(FactilizaClientException ex, WebRequest request) {
        log.warn("Factiliza respondió con error: {}", ex.getMessage());
        return buildResponseEntity(new ApiError(HttpStatus.BAD_GATEWAY, "No se pudo consultar el documento", request.getDescription(false)));
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ApiError> handleDataIntegrity(DataIntegrityViolationException ex, WebRequest request) {
        log.warn("Conflicto de integridad en {}: {}", request.getDescription(false), ex.getMostSpecificCause().getMessage());
        return buildResponseEntity(new ApiError(HttpStatus.CONFLICT, "El registro ya existe o está siendo usado por otro", request.getDescription(false)));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiError> handleValidationExceptions(MethodArgumentNotValidException ex, WebRequest request) {
        Map<String, List<String>> errors = new HashMap<>();
        ex.getBindingResult().getAllErrors().forEach((error) -> {
            String fieldName = error instanceof FieldError ? ((FieldError) error).getField() : error.getObjectName();
            String errorMessage = error.getDefaultMessage();
            errors.computeIfAbsent(fieldName, k -> new ArrayList<>()).add(errorMessage);
        });
        ApiError apiError = new ApiError(HttpStatus.BAD_REQUEST, "Error de validación", request.getDescription(false));
        apiError.setErrors(errors);
        return buildResponseEntity(apiError);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiError> handleTypeMismatch(MethodArgumentTypeMismatchException ex, WebRequest request) {
        String message = String.format("El parámetro '%s' debe ser de tipo '%s'", ex.getName(), Objects.requireNonNull(ex.getRequiredType()).getSimpleName());
        return buildResponseEntity(new ApiError(HttpStatus.BAD_REQUEST, message, request.getDescription(false)));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiError> handleHttpMessageNotReadable(HttpMessageNotReadableException ex, WebRequest request) {
        String specificMsg = buildHttpMessageNotReadableMessage(ex);
        return buildResponseEntity(new ApiError(HttpStatus.BAD_REQUEST, specificMsg, request.getDescription(false)));
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<ApiError> handleNoResourceFound(NoResourceFoundException ex, WebRequest request) {
        return buildResponseEntity(new ApiError(HttpStatus.NOT_FOUND, "Recurso no encontrado: " + ex.getResourcePath(), request.getDescription(false)));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiError> handleGenericException(Exception ex, WebRequest request) {
        // Errores propios de Spring MVC (método no soportado, parámetro faltante...) traen su código HTTP
        if (ex instanceof ErrorResponse springError) {
            HttpStatus status = HttpStatus.valueOf(springError.getStatusCode().value());
            return buildResponseEntity(new ApiError(status, springError.getBody().getDetail(), request.getDescription(false)));
        }
        return unexpected(ex, request);
    }

    @ExceptionHandler(S3Exception.class)
    public ResponseEntity<ApiError> handleS3Exception(S3Exception ex, WebRequest request) {
        return unexpected(ex, request);
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ApiError> handleAccessDenied(AccessDeniedException ex, WebRequest request) {
        return buildResponseEntity(new ApiError(HttpStatus.FORBIDDEN, "No tienes permiso para realizar esta acción", request.getDescription(false)));
    }

    @ExceptionHandler(AuthenticationException.class)
    public ResponseEntity<ApiError> handleAuthentication(AuthenticationException ex, WebRequest request) {
        return buildResponseEntity(new ApiError(HttpStatus.UNAUTHORIZED, "Sesión no válida o expirada", request.getDescription(false)));
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<ApiError> handleIllegalState(IllegalStateException ex, WebRequest request) {
        return buildResponseEntity(new ApiError(HttpStatus.CONFLICT, ex.getMessage(), request.getDescription(false)));
    }

    /** Registra el detalle en el log y no lo expone al cliente. */
    private ResponseEntity<ApiError> unexpected(Exception ex, WebRequest request) {
        log.error("Error no controlado en {}", request.getDescription(false), ex);
        return buildResponseEntity(new ApiError(HttpStatus.INTERNAL_SERVER_ERROR, "Error inesperado en el servidor", request.getDescription(false)));
    }

    private String buildHttpMessageNotReadableMessage(HttpMessageNotReadableException ex) {
        String specificMsg = "Cuerpo de la solicitud malformado";
        Throwable cause = ex.getCause();

        if (cause != null && cause.getMessage() != null) {
            String msg = cause.getMessage();

            if (msg.contains("not one of the values accepted for Enum class")) {
                int start = msg.indexOf("[");
                int end = msg.indexOf("]");
                String validValues = (start != -1 && end != -1) ? msg.substring(start + 1, end) : "";
                specificMsg = "Valor inválido para un campo enum. Debe ser uno de: " + validValues;
            } else if (msg.contains("Cannot deserialize value of type")) {
                int typeStart = msg.indexOf("`");
                int typeEnd = msg.indexOf("`", typeStart + 1);
                String type = (typeStart != -1 && typeEnd != -1) ? msg.substring(typeStart + 1, typeEnd) : "tipo desconocido";
                specificMsg = "Tipo de dato inválido. Se esperaba: " + type;
            } else if (msg.contains("Unexpected character") || msg.contains("Unrecognized token")) {
                specificMsg = "JSON mal formado o contiene caracteres no válidos.";
            } else {
                specificMsg = "Error al deserializar el cuerpo de la solicitud.";
            }
        }
        return specificMsg;
    }

    private ResponseEntity<ApiError> buildResponseEntity(ApiError apiError) {
        return new ResponseEntity<>(apiError, apiError.getStatus());
    }

    @Getter @Setter
    @AllArgsConstructor @NoArgsConstructor
    public static class ApiError {
        private LocalDateTime timestamp = LocalDateTime.now();
        private HttpStatus status;
        private String message;
        private String details;
        private Map<String, List<String>> errors;

        public ApiError(HttpStatus status, String message, String details) {
            this.status = status;
            this.message = message;
            this.details = details;
        }
    }
}
