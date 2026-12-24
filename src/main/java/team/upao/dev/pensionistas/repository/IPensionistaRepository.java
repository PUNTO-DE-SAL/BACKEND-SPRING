package team.upao.dev.pensionistas.repository;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import team.upao.dev.pensionistas.model.PensionistaModel;

import java.util.List;
import java.util.Optional;

@Repository
public interface IPensionistaRepository extends JpaRepository<PensionistaModel, Long> {
    List<PensionistaModel> findAllByActiveTrue();

    /** Bloquea la fila: renovar, separar y entregar a la vez no pierde créditos. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT p FROM PensionistaModel p WHERE p.id = :id")
    Optional<PensionistaModel> findByIdForUpdate(@Param("id") Long id);
}
