package team.upao.dev.exceptions;

/** Sin respuesta clara de Nubefact: la operación pudo haberse realizado o no. */
public class NubefactUnavailableException extends IllegalStateException {
    public NubefactUnavailableException(Throwable cause) {
        super("Nubefact no responde. Inténtalo de nuevo en unos minutos", cause);
    }
}
