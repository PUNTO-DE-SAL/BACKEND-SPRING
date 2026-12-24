package team.upao.dev.vouchers.repository;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import team.upao.dev.common.utils.SearchText;
import team.upao.dev.vouchers.enums.VoucherStatus;
import team.upao.dev.vouchers.model.VoucherModel;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface IVoucherRepository extends JpaRepository<VoucherModel, Long> {

    /** Por número (con su serie, si se indica) o por cliente. status en null no filtra. */
    @Query("""
            SELECT v FROM VoucherModel v
            WHERE (:status IS NULL OR v.status = :status)
              AND v.issuedAt >= :start AND v.issuedAt < :end
              AND ((TRIM(LEADING '0' FROM v.number) = :number AND (:series = '' OR UPPER(v.series) = :series)) OR"""
            + SearchText.FOLD + "concat(coalesce(v.customerName, ''), ' ', coalesce(v.customerDocument, ''), ' ', v.series)"
            + SearchText.END_FOLD + "LIKE :text ESCAPE '!')")
    Page<VoucherModel> search(@Param("status") VoucherStatus status, @Param("start") Instant start, @Param("end") Instant end,
                              @Param("series") String series, @Param("number") String number,
                              @Param("text") String text, Pageable pageable);

    /** Mayor número usado en la serie, o vacío si no tiene comprobantes. */
    @Query("SELECT MAX(CAST(v.number AS integer)) FROM VoucherModel v WHERE v.series = :series")
    Optional<Integer> findMaxNumberBySeries(@Param("series") String series);

    /** Hasta el fin de la transacción, nadie más reserva ni libera números de la serie. */
    @Query(value = "SELECT CAST(pg_advisory_xact_lock(hashtext(:series)) AS text)", nativeQuery = true)
    String lockSeries(@Param("series") String series);

    @Query("""
            SELECT COUNT(v) > 0 FROM VoucherModel v
            WHERE v.paymentModel.id = :paymentId AND v.status NOT IN (
                team.upao.dev.vouchers.enums.VoucherStatus.REJECTED, team.upao.dev.vouchers.enums.VoucherStatus.VOIDED)
            """)
    boolean existsActiveByPaymentId(@Param("paymentId") Long paymentId);

    @Query("""
            SELECT v FROM VoucherModel v
            WHERE v.id IN (SELECT MAX(o.id) FROM VoucherModel o WHERE o.paymentModel.id IN :paymentIds GROUP BY o.paymentModel.id)
            """)
    List<VoucherModel> findLatestByPaymentIds(@Param("paymentIds") Collection<Long> paymentIds);

    /** Ventas cuyo último comprobante quedó sin confirmar, rechazado o sin respuesta de SUNAT desde antes de la fecha indicada. */
    @Query("""
            SELECT v FROM VoucherModel v
            WHERE v.paymentModel IS NOT NULL AND (
                v.status IN (team.upao.dev.vouchers.enums.VoucherStatus.PENDING, team.upao.dev.vouchers.enums.VoucherStatus.REJECTED)
                OR (v.issuedAt < :waitingSince AND v.status IN (
                    team.upao.dev.vouchers.enums.VoucherStatus.SENT, team.upao.dev.vouchers.enums.VoucherStatus.VOIDING)))
              AND NOT EXISTS (SELECT o.id FROM VoucherModel o WHERE o.paymentModel = v.paymentModel AND o.id > v.id)
            ORDER BY v.id
            """)
    List<VoucherModel> findUnresolved(@Param("waitingSince") Instant waitingSince);

    /** Primero los nuevos: unos pocos atascados no deben retrasar a los del día. */
    List<VoucherModel> findTop200ByStatusInAndIssuedAtAfterOrderByIssuedAtDesc(Collection<VoucherStatus> statuses, Instant after);
}
