package team.upao.dev.vouchers.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import team.upao.dev.vouchers.enums.VoucherStatus;
import team.upao.dev.vouchers.model.VoucherModel;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface IVoucherRepository extends JpaRepository<VoucherModel, Long> {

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

    /** Ventas cuyo último comprobante quedó en alguno de estos estados. */
    @Query("""
            SELECT v FROM VoucherModel v
            WHERE v.paymentModel IS NOT NULL AND v.status IN :statuses
              AND NOT EXISTS (SELECT o.id FROM VoucherModel o WHERE o.paymentModel = v.paymentModel AND o.id > v.id)
            ORDER BY v.id
            """)
    List<VoucherModel> findLatestByStatuses(@Param("statuses") Collection<VoucherStatus> statuses);

    List<VoucherModel> findTop50ByStatusInAndIssuedAtAfterOrderByIssuedAt(Collection<VoucherStatus> statuses, Instant after);
}
