package team.upao.dev.shifts.repository;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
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

    /** Turno abierto, que nadie puede cerrar hasta que termine la transacción. */
    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query("SELECT s FROM ShiftModel s WHERE s.status = team.upao.dev.shifts.enums.ShiftStatus.OPEN")
    Optional<ShiftModel> lockOpen();

    /** Espera a los cobros en efectivo que se estén guardando. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM ShiftModel s WHERE s.id = :id")
    Optional<ShiftModel> findByIdForUpdate(@Param("id") Long id);

    @Query("""
            SELECT COUNT(s) > 0 FROM ShiftModel s
            WHERE s.status = team.upao.dev.shifts.enums.ShiftStatus.CLOSED AND :moment BETWEEN s.openedAt AND s.closedAt
            """)
    boolean existsClosedAt(@Param("moment") Instant moment);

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
