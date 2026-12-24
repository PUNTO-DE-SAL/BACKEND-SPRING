package team.upao.dev.exceptions;

import lombok.Getter;

/** Nubefact respondió que no: la operación no se realizó. */
@Getter
public class NubefactRejectedException extends IllegalArgumentException {
    public static final int ALREADY_EXISTS = 23;
    public static final int NOT_FOUND = 24;

    private final int code;

    public NubefactRejectedException(int code, String reason) {
        super("Nubefact rechazó la operación" + (reason == null || reason.isBlank() ? "" : ": " + reason));
        this.code = code;
    }
}
