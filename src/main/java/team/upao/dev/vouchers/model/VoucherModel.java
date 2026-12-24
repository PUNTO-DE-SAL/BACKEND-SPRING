package team.upao.dev.vouchers.model;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import jakarta.persistence.*;
import lombok.*;
import team.upao.dev.payments.model.PaymentModel;
import team.upao.dev.vouchers.enums.CurrencyType;
import team.upao.dev.vouchers.enums.VoucherStatus;
import team.upao.dev.vouchers.enums.VoucherType;

import java.time.Instant;

@Getter
@Setter
@AllArgsConstructor
@NoArgsConstructor
@Builder
@Entity
@Table(name = "vouchers")
public class VoucherModel {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String series;

    @Column(nullable = false)
    private String number;

    /** Los comprobantes anteriores a V27 no reservaban su número y podrían repetirlo. */
    @Column(nullable = false)
    @Builder.Default
    private Boolean reserved = true;

    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    private VoucherType voucherType;

    @Column(nullable = false)
    @Enumerated(EnumType.STRING)
    @Builder.Default
    private VoucherStatus status = VoucherStatus.PENDING;

    @Column(nullable = false)
    private Instant issuedAt;

    @Builder.Default
    @Enumerated(EnumType.STRING)
    private CurrencyType currency = CurrencyType.PEN;

    @JdbcTypeCode(SqlTypes.NUMERIC)
    private Double igvPercentage;

    @Column(nullable = false)
    @JdbcTypeCode(SqlTypes.NUMERIC)
    private Double totalGravada;

    @Column(nullable = false)
    @JdbcTypeCode(SqlTypes.NUMERIC)
    private Double totalIgv;

    @Column(nullable = false)
    @JdbcTypeCode(SqlTypes.NUMERIC)
    private Double total;

    private String observations;

    /** "-" cuando el cliente no se identifica. */
    @Column(nullable = false)
    @Builder.Default
    private String customerDocType = "-";
    private String customerDocument;
    private String customerName;
    private String customerAddress;
    private String customerEmail;

    private String sunatMessage;
    private String voidReason;

    @Column(nullable = false)
    @Builder.Default
    private String pdfUrl = "";

    @Column(nullable = false)
    @Builder.Default
    private String xmlUrl = "";

    private String cdrUrl;

    @Column(nullable = false)
    @Builder.Default
    private String qrCodeString = "";

    @Column(nullable = false)
    @Builder.Default
    private String barCode = "";

    /** null si el pago se eliminó después de anular el comprobante. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "payment_id")
    private PaymentModel paymentModel;
}
