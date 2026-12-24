package team.upao.dev.payments.repository;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import team.upao.dev.common.utils.SearchText;
import team.upao.dev.payments.enums.PaymentType;
import team.upao.dev.payments.model.PaymentModel;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface IPaymentRepository extends JpaRepository<PaymentModel, Long> {
    @Query("SELECT p FROM PaymentModel p WHERE p.order.id = :orderId")
    Optional<PaymentModel> findByOrderId(@Param("orderId") UUID orderId);

    @Query("SELECT p.order.id FROM PaymentModel p WHERE p.externalId = :externalId")
    Optional<UUID> findOrderIdByExternalId(@Param("externalId") String externalId);

    /**
     * El cliente puede estar en el pago o solo en su comprobante.
     * state y paymentType en null no filtran, igual que una mesa vacía o el patrón "%".
     * withoutVoucher deja solo los pagados sin comprobante vigente.
     */
    @Query("""
            SELECT p FROM PaymentModel p LEFT JOIN p.customer c LEFT JOIN p.order o LEFT JOIN o.table t
            WHERE (:state IS NULL OR p.state = :state)
              AND (:paymentType IS NULL OR p.paymentType = :paymentType)
              AND (:withoutVoucher = FALSE OR (p.state = 'paid' AND NOT EXISTS (
                SELECT v.id FROM VoucherModel v WHERE v.paymentModel = p AND v.status NOT IN (
                    team.upao.dev.vouchers.enums.VoucherStatus.REJECTED, team.upao.dev.vouchers.enums.VoucherStatus.VOIDED))))
              AND (:tableNumber = '' OR t.number = :tableNumber)
              AND p.createdAt >= :start AND p.createdAt < :end
              AND (p.id = :id OR""" + SearchText.CUSTOMER + "LIKE :customer ESCAPE '!'"
            + " OR" + SearchText.FOLD + "o.customerName" + SearchText.END_FOLD + "LIKE :customer ESCAPE '!'"
            + " OR EXISTS (SELECT v.id FROM VoucherModel v WHERE v.paymentModel = p AND" + SearchText.VOUCHER_CUSTOMER
            + "LIKE :customer ESCAPE '!'))")
    Page<PaymentModel> search(@Param("state") String state, @Param("paymentType") PaymentType paymentType,
                              @Param("withoutVoucher") boolean withoutVoucher, @Param("tableNumber") String tableNumber,
                              @Param("start") Instant start, @Param("end") Instant end,
                              @Param("id") long id, @Param("customer") String customer, Pageable pageable);
}
