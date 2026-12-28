package team.upao.dev.common.utils;

import java.util.Arrays;
import java.util.Optional;

/** Formatos de imagen aceptados, reconocidos por su contenido y no por lo que declara quien la envía. */
public enum ImageFormat {
    PNG("png"), JPEG("jpeg"), WEBP("webp");

    private final String subtype;

    ImageFormat(String subtype) {
        this.subtype = subtype;
    }

    public String subtype() {
        return subtype;
    }

    public String mimeType() {
        return "image/" + subtype;
    }

    public static Optional<ImageFormat> detect(byte[] bytes) {
        return Arrays.stream(values()).filter(format -> format.matches(bytes)).findFirst();
    }

    private boolean matches(byte[] bytes) {
        return switch (this) {
            case PNG -> hasBytes(bytes, 0, 0x89, 'P', 'N', 'G');
            case JPEG -> hasBytes(bytes, 0, 0xFF, 0xD8, 0xFF);
            case WEBP -> hasBytes(bytes, 0, 'R', 'I', 'F', 'F') && hasBytes(bytes, 8, 'W', 'E', 'B', 'P');
        };
    }

    private static boolean hasBytes(byte[] bytes, int offset, int... expected) {
        if (bytes.length < offset + expected.length) return false;
        for (int i = 0; i < expected.length; i++) {
            if ((bytes[offset + i] & 0xFF) != expected[i]) return false;
        }
        return true;
    }
}
