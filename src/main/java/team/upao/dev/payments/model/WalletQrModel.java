package team.upao.dev.payments.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;
import team.upao.dev.payments.enums.PaymentType;

import java.time.Instant;

/** QR del negocio para cobrar por Yape o por Plin. */
@Getter
@NoArgsConstructor
@AllArgsConstructor
@Entity
@Table(name = "wallet_qr")
public class WalletQrModel {
    @Id
    @Enumerated(EnumType.STRING)
    private PaymentType paymentType;

    /** Imagen como data URL */
    @Column(nullable = false, columnDefinition = "TEXT")
    private String image;

    @Column(nullable = false)
    private Instant updatedAt;
}
