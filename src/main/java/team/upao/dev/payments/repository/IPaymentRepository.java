package team.upao.dev.payments.repository;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import team.upao.dev.payments.enums.PaymentType;
import team.upao.dev.payments.model.PaymentModel;

import java.util.Optional;
import java.util.UUID;

@Repository
public interface IPaymentRepository extends JpaRepository<PaymentModel, Long> {
    @Query("SELECT p FROM PaymentModel p WHERE p.order.id = :orderId")
    Optional<PaymentModel> findByOrderId(@Param("orderId") UUID orderId);

    @Query("SELECT p.order.id FROM PaymentModel p WHERE p.externalId = :externalId")
    Optional<UUID> findOrderIdByExternalId(@Param("externalId") String externalId);

    /** Los filtros en null no se aplican. withoutVoucher deja solo los pagados sin comprobante vigente. */
    @Query("""
            SELECT p FROM PaymentModel p
            WHERE (:state IS NULL OR p.state = :state)
              AND (:paymentType IS NULL OR p.paymentType = :paymentType)
              AND (:withoutVoucher = FALSE OR (p.state = 'paid' AND NOT EXISTS (
                SELECT v.id FROM VoucherModel v WHERE v.paymentModel = p AND v.status NOT IN (
                    team.upao.dev.vouchers.enums.VoucherStatus.REJECTED, team.upao.dev.vouchers.enums.VoucherStatus.VOIDED))))
            """)
    Page<PaymentModel> search(@Param("state") String state, @Param("paymentType") PaymentType paymentType,
                              @Param("withoutVoucher") boolean withoutVoucher, Pageable pageable);
}
