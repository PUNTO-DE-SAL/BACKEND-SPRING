package team.upao.dev.shifts.repository;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import team.upao.dev.shifts.enums.ShiftStatus;
import team.upao.dev.shifts.model.ShiftModel;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;

@Repository
public interface IShiftRepository extends JpaRepository<ShiftModel, Long> {

    Optional<ShiftModel> findFirstByStatusOrderByOpenedAtDesc(ShiftStatus status);

    Page<ShiftModel> findAllByOrderByOpenedAtDesc(Pageable pageable);

    boolean existsByStatus(ShiftStatus status);

    /** Suma de pagos en efectivo confirmados durante el período del turno */
    @Query("""
            SELECT COALESCE(SUM(p.amount), 0)
            FROM PaymentModel p
            WHERE p.paymentType = team.upao.dev.payments.enums.PaymentType.CASH
              AND p.state = 'paid'
              AND p.paidAt BETWEEN :from AND :to
            """)
    BigDecimal sumCashPaymentsBetween(@Param("from") Instant from, @Param("to") Instant to);
}
