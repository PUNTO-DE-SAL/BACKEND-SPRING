package team.upao.dev.payments.service;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import team.upao.dev.payments.dto.WalletQrDto;
import team.upao.dev.payments.enums.PaymentType;
import team.upao.dev.payments.model.WalletQrModel;
import team.upao.dev.payments.repository.IWalletQrRepository;

import java.time.Instant;
import java.util.Base64;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** QR propio de Yape y de Plin que se muestra al cobrar. */
@Slf4j
@Service
@RequiredArgsConstructor
public class WalletQrService {
    private static final int MAX_BYTES = 1024 * 1024;
    private static final int MAX_LENGTH = MAX_BYTES * 4 / 3 + 64;
    private static final Pattern DATA_URL_PREFIX = Pattern.compile("data:image/(png|jpeg|webp);base64,");

    private final IWalletQrRepository walletQrRepository;

    @Transactional(readOnly = true)
    public WalletQrDto find(PaymentType type) {
        requireOwnQr(type);
        return new WalletQrDto(walletQrRepository.findById(type)
                .map(WalletQrModel::getImage)
                .orElse(null));
    }

    @Transactional
    public WalletQrDto save(PaymentType type, String image) {
        requireOwnQr(type);
        validate(image);
        walletQrRepository.save(new WalletQrModel(type, image, Instant.now()));
        // Quien cambia este QR decide a qué cuenta llega el dinero
        log.warn("QR de {} reemplazado por {}", type, SecurityContextHolder.getContext().getAuthentication().getName());
        return new WalletQrDto(image);
    }

    private static void requireOwnQr(PaymentType type) {
        if (!type.hasOwnQr()) throw new IllegalArgumentException("Solo Yape y Plin tienen QR propio");
    }

    private static void validate(String image) {
        if (image.length() > MAX_LENGTH) {
            throw new IllegalArgumentException("La imagen del QR no puede pesar más de 1 MB");
        }
        Matcher prefix = DATA_URL_PREFIX.matcher(image);
        if (!prefix.lookingAt() || !isImage(prefix.group(1), image.substring(prefix.end()))) {
            throw new IllegalArgumentException("El QR debe ser una imagen PNG, JPG o WEBP");
        }
    }

    /** Comprueba que el contenido corresponda al formato declarado. */
    private static boolean isImage(String format, String base64) {
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(base64);
        } catch (IllegalArgumentException e) {
            return false;
        }
        return switch (format) {
            case "png" -> hasBytes(bytes, 0, 0x89, 'P', 'N', 'G');
            case "jpeg" -> hasBytes(bytes, 0, 0xFF, 0xD8, 0xFF);
            default -> hasBytes(bytes, 0, 'R', 'I', 'F', 'F') && hasBytes(bytes, 8, 'W', 'E', 'B', 'P');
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
