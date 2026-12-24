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

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface IOrderRepository extends JpaRepository<OrderModel, UUID> {
    Page<OrderModel> findAllByOrderStatus(Pageable pageable, OrderStatus status);
    Page<OrderModel> findAllByOrderStatusIn(Pageable pageable, List<OrderStatus> orderStatuses);
    Page<OrderModel> findAllByTableIdInAndOrderStatusIn(Pageable pageable, List<Long> tableIds, List<OrderStatus> orderStatuses);
    Optional<List<OrderModel>> findByTableIdIn(List<Long> tableIds);
    Page<OrderModel> findAllByTableIdAndOrderStatusNotIn(Pageable pageable, Long tableId, List<OrderStatus> excluded);
    Page<OrderModel> findAllByTableNumberAndOrderStatusNotIn(Pageable pageable, String number, List<OrderStatus> excluded);
    boolean existsByTableId(Long tableId);
    boolean existsByTableIdAndOrderStatusIn(Long tableId, List<OrderStatus> orderStatuses);
    boolean existsByTableIdAndIdNotAndOrderStatusIn(Long tableId, UUID id, List<OrderStatus> orderStatuses);

    /** Bloquea la fila: evita cobrar, cancelar o editar el mismo pedido en paralelo. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM OrderModel o WHERE o.id = :id")
    Optional<OrderModel> findByIdForUpdate(@Param("id") UUID id);

    @Query("SELECT o FROM OrderModel o" +
            " LEFT JOIN PaymentModel p ON o.id = p.order.id " +
            " WHERE o.id = :orderId")
    Optional<OrderModel> findByOrderIdInPaymentModel(@Param("orderId") UUID orderId);
}
