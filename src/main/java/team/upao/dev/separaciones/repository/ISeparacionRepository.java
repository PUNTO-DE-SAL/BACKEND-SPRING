package team.upao.dev.separaciones.repository;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import team.upao.dev.separaciones.model.SeparacionModel;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
public interface ISeparacionRepository extends JpaRepository<SeparacionModel, Long> {
    List<SeparacionModel> findAllByDateOrderByCreatedAtAsc(LocalDate date);

    /** Las del día y las anteriores que nadie entregó ni canceló. */
    @Query("""
            SELECT s FROM SeparacionModel s
            WHERE s.date = :date OR (s.date < :date AND s.status IN (
                team.upao.dev.separaciones.enums.SeparacionStatus.PENDIENTE, team.upao.dev.separaciones.enums.SeparacionStatus.LISTA))
            ORDER BY s.date, s.createdAt
            """)
    List<SeparacionModel> findByDateAndUnfinishedBefore(@Param("date") LocalDate date);

    /** Bloquea la fila: evita entregar o cancelar dos veces la misma. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT s FROM SeparacionModel s WHERE s.id = :id")
    Optional<SeparacionModel> findByIdForUpdate(@Param("id") Long id);

    interface ReservedCredits {
        Long getPensionistaId();
        Long getCredits();
    }

    /** Créditos comprometidos en separaciones que aún no se entregan. */
    @Query("""
            SELECT s.pensionista.id AS pensionistaId, SUM(s.credits) AS credits FROM SeparacionModel s
            WHERE s.pensionista.id IN :pensionistaIds AND s.status IN (
                team.upao.dev.separaciones.enums.SeparacionStatus.PENDIENTE, team.upao.dev.separaciones.enums.SeparacionStatus.LISTA)
            GROUP BY s.pensionista.id
            """)
    List<ReservedCredits> findReservedCredits(@Param("pensionistaIds") Collection<Long> pensionistaIds);
}
