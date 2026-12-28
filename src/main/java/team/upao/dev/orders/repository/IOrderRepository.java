package team.upao.dev.orders.repository;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import team.upao.dev.orders.enums.OrderStatus;
import team.upao.dev.orders.model.OrderModel;
import team.upao.dev.separaciones.dto.SeparacionOrderDto;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface IOrderRepository extends JpaRepository<OrderModel, UUID> {
    @Query("""
            SELECT o FROM OrderModel o LEFT JOIN o.table t
            WHERE o.orderStatus IN :statuses
              AND (:tableNumber = '' OR t.number = :tableNumber)
              AND (:takeaway = FALSE OR (t.id IS NULL AND o.separacion IS NULL))
              AND o.createdAt >= :start AND o.createdAt < :end
            """)
    Page<OrderModel> search(@Param("statuses") List<OrderStatus> statuses, @Param("tableNumber") String tableNumber,
                            @Param("takeaway") boolean takeaway,
                            @Param("start") Instant start, @Param("end") Instant end, Pageable pageable);
    Page<OrderModel> findAllByOrderStatusIn(Pageable pageable, List<OrderStatus> orderStatuses);
    Page<OrderModel> findAllByTableIdInAndOrderStatusIn(Pageable pageable, List<Long> tableIds, List<OrderStatus> orderStatuses);
    Page<OrderModel> findAllByTableIdAndOrderStatusNotIn(Pageable pageable, Long tableId, List<OrderStatus> excluded);
    Page<OrderModel> findAllByTableNumberAndOrderStatusNotIn(Pageable pageable, String number, List<OrderStatus> excluded);
    boolean existsByTableId(Long tableId);
    boolean existsByTableIdAndOrderStatusIn(Long tableId, List<OrderStatus> orderStatuses);
    /** Pedidos para llevar a ese nombre, sin distinguir mayúsculas. */
    @Query("""
            SELECT o.id FROM OrderModel o
            WHERE o.table IS NULL AND o.separacion IS NULL AND LOWER(o.customerName) = LOWER(:name)
              AND o.orderStatus IN :statuses
            """)
    List<UUID> findTakeawayIds(@Param("name") String name, @Param("statuses") List<OrderStatus> statuses);
    boolean existsByTableIdAndIdNotAndOrderStatusIn(Long tableId, UUID id, List<OrderStatus> orderStatuses);

    @Query("""
            SELECT new team.upao.dev.separaciones.dto.SeparacionOrderDto(o.separacion.id, o.id, o.orderStatus)
            FROM OrderModel o WHERE o.separacion.id IN :separacionIds
            """)
    List<SeparacionOrderDto> findBySeparacionIds(@Param("separacionIds") Collection<Long> separacionIds);

    /** Bloquea la fila: evita cobrar, cancelar o editar el mismo pedido en paralelo. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM OrderModel o WHERE o.id = :id")
    Optional<OrderModel> findByIdForUpdate(@Param("id") UUID id);
}
