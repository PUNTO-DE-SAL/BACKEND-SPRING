package team.upao.dev.common.utils;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.text.Normalizer;
import java.util.Locale;

/** Búsqueda por texto sin distinguir mayúsculas ni tildes. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public class SearchText {
    /** Aplica a una expresión JPQL lo mismo que {@link #fold}: FOLD + expresión + END_FOLD. */
    public static final String FOLD = " translate(lower(";
    public static final String END_FOLD = "), 'ÁÉÍÓÚÜÑáéíóúüñ', 'aeiouunaeiouun') ";

    /** Nombre completo, en cualquier orden, y documento del cliente con alias c, que puede faltar. */
    public static final String CUSTOMER = FOLD + "concat(coalesce(c.name, ''), ' ', coalesce(c.lastname, ''), ' ', "
            + "coalesce(c.name, ''), ' ', coalesce(c.documentNumber, ''))" + END_FOLD;

    /** Cliente y documento impresos en el comprobante con alias v. */
    public static final String VOUCHER_CUSTOMER = FOLD
            + "concat(coalesce(v.customerName, ''), ' ', coalesce(v.customerDocument, ''))" + END_FOLD;

    /** Con menos cifras, un número se toma como identificador y no como parte de un documento. */
    private static final int MIN_DOCUMENT_DIGITS = 4;

    public static String fold(String text) {
        if (text == null) return "";
        return Normalizer.normalize(text, Normalizer.Form.NFD).replaceAll("\\p{M}", "")
                .toLowerCase(Locale.ROOT).trim().replaceAll("\\s+", " ");
    }

    /** Patrón para {@code LIKE ... ESCAPE '!'}: contiene el texto; sin texto acepta todo. */
    public static String contains(String text) {
        String folded = fold(text).replace("!", "!!").replace("%", "!%").replace("_", "!_");
        return folded.isEmpty() ? "%" : "%" + folded + "%";
    }

    /** Como {@link #contains}, pero un número corto no coincide con ningún documento. */
    public static String containsUnlessShortNumber(String text) {
        String folded = fold(text);
        return folded.matches("\\d+") && folded.length() < MIN_DOCUMENT_DIGITS ? "" : contains(text);
    }

    /** El identificador escrito, o -1 si el texto no es un número. */
    public static long id(String text) {
        String folded = fold(text);
        return folded.matches("\\d{1,18}") ? Long.parseLong(folded) : -1;
    }
}
