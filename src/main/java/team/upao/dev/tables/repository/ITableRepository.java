package team.upao.dev.tables.repository;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import team.upao.dev.tables.enums.TableStatus;
import team.upao.dev.tables.model.TableModel;

import java.util.Optional;

@Repository
public interface ITableRepository extends JpaRepository<TableModel, Long> {
    Page<TableModel> findAllByStatus(Pageable pageable, TableStatus status);
    Optional<TableModel> findByNumber(String number);
    Boolean existsByNumber(String number);

    /** Bloquea la mesa: dos pedidos a la vez no pueden abrirse sobre ella. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT t FROM TableModel t WHERE t.id = :id")
    Optional<TableModel> findByIdForUpdate(@Param("id") Long id);
}
