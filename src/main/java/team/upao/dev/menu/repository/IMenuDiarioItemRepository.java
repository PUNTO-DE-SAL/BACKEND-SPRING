package team.upao.dev.menu.repository;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import team.upao.dev.menu.model.MenuDiarioItemModel;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

@Repository
public interface IMenuDiarioItemRepository extends JpaRepository<MenuDiarioItemModel, Long> {

    @Query("SELECT m FROM MenuDiarioItemModel m JOIN FETCH m.product p LEFT JOIN FETCH p.productType WHERE m.product.id = :productId AND m.date = :date")
    Optional<MenuDiarioItemModel> findByProductIdAndDate(@Param("productId") Long productId, @Param("date") LocalDate date);

    /** Bloquea la fila: dos pedidos o separaciones a la vez no toman las mismas porciones. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT m FROM MenuDiarioItemModel m WHERE m.product.id = :productId AND m.date = :date")
    Optional<MenuDiarioItemModel> findForUpdate(@Param("productId") Long productId, @Param("date") LocalDate date);

    @Query("SELECT m FROM MenuDiarioItemModel m JOIN FETCH m.product p LEFT JOIN FETCH p.productType WHERE m.date = :date ORDER BY p.id")
    List<MenuDiarioItemModel> findAllByDateOrderByProductId(@Param("date") LocalDate date);

    interface UsedPortions {
        Long getProductId();
        Long getUnits();
    }

    /** Porciones pedidas; de un pedido cancelado solo cuenta lo que cocina ya preparó. Las separaciones van aparte. */
    @Query("""
            SELECT l.product.id AS productId, SUM(CASE WHEN o.orderStatus = team.upao.dev.orders.enums.OrderStatus.CANCELLED
                THEN l.servedQuantity ELSE l.quantity END) AS units
            FROM ProductOrderModel l JOIN l.order o
            WHERE o.separacion IS NULL AND o.createdAt >= :start AND o.createdAt < :end
            GROUP BY l.product.id
            """)
    List<UsedPortions> findOrderedPortions(@Param("start") Instant start, @Param("end") Instant end);

    @Query("""
            SELECT i.product.id AS productId, SUM(i.quantity) AS units FROM SeparacionItemModel i JOIN i.separacion s
            WHERE s.date = :date AND s.status <> team.upao.dev.separaciones.enums.SeparacionStatus.CANCELADA
            GROUP BY i.product.id
            """)
    List<UsedPortions> findReservedPortions(@Param("date") LocalDate date);
}
