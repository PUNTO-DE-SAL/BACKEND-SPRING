package team.upao.dev.reports.service.impl;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import team.upao.dev.common.utils.BusinessTime;
import team.upao.dev.reports.dto.DailySaleDto;
import team.upao.dev.reports.dto.SalesSummaryDto;
import team.upao.dev.reports.dto.TopProductDto;
import team.upao.dev.reports.service.ReportService;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

@Service
@RequiredArgsConstructor
public class ReportServiceImpl implements ReportService {

    @PersistenceContext
    private EntityManager em;

    /** paid_at se guarda en UTC: el día del restaurante empieza a las 05:00 UTC. */
    private static LocalDateTime startOfDayUtc(LocalDate date) {
        return LocalDateTime.ofInstant(BusinessTime.startOfDay(date), ZoneOffset.UTC);
    }

    @Override
    @Transactional(readOnly = true)
    public SalesSummaryDto getSalesSummary(LocalDate from, LocalDate to) {
        LocalDateTime fromDt = startOfDayUtc(from);
        LocalDateTime toDt   = startOfDayUtc(to.plusDays(1));

        // Total revenue y pedidos cobrados
        Object[] totals = (Object[]) em.createNativeQuery("""
                SELECT COUNT(*)::BIGINT, COALESCE(SUM(total_price), 0)
                FROM orders
                WHERE order_status = 'PAID'
                  AND paid_at >= :from AND paid_at < :to
                """)
                .setParameter("from", fromDt)
                .setParameter("to", toDt)
                .getSingleResult();

        long totalOrders = ((Number) totals[0]).longValue();
        BigDecimal totalRevenue = new BigDecimal(totals[1].toString());
        BigDecimal averageTicket = totalOrders > 0
                ? totalRevenue.divide(BigDecimal.valueOf(totalOrders), 2, RoundingMode.HALF_UP)
                : BigDecimal.ZERO;

        // Desglose por tipo de pago (amount en centavos → dividir entre 100)
        List<Object[]> byType = em.createNativeQuery("""
                SELECT p.payment_type,
                       COUNT(*)::BIGINT,
                       COALESCE(SUM(p.amount), 0)
                FROM payments p
                WHERE p.state = 'paid'
                  AND p.paid_at >= :from AND p.paid_at < :to
                GROUP BY p.payment_type
                """)
                .setParameter("from", fromDt)
                .setParameter("to", toDt)
                .getResultList();

        long cashOrders = 0L; BigDecimal cashRevenue = BigDecimal.ZERO;
        long walletOrders = 0L; BigDecimal walletRevenue = BigDecimal.ZERO;

        for (Object[] row : byType) {
            String type  = (String) row[0];
            long count   = ((Number) row[1]).longValue();
            BigDecimal amount = new BigDecimal(row[2].toString())
                    .divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP);
            if ("CASH".equals(type))          { cashOrders = count;   cashRevenue = amount; }
            else {
                // Digital: QR de Culqi, Yape y Plin
                walletOrders += count;
                walletRevenue = walletRevenue.add(amount);
            }
        }

        return SalesSummaryDto.builder()
                .totalRevenue(totalRevenue)
                .totalOrders(totalOrders)
                .averageTicket(averageTicket)
                .totalCashOrders(cashOrders)
                .totalWalletOrders(walletOrders)
                .totalCashRevenue(cashRevenue)
                .totalWalletRevenue(walletRevenue)
                .build();
    }

    @Override
    @Transactional(readOnly = true)
    public List<DailySaleDto> getDailySales(LocalDate from, LocalDate to) {
        LocalDateTime fromDt = startOfDayUtc(from);
        LocalDateTime toDt   = startOfDayUtc(to.plusDays(1));

        List<Object[]> rows = em.createNativeQuery("""
                SELECT CAST(paid_at AT TIME ZONE 'UTC' AT TIME ZONE 'America/Lima' AS DATE) AS sale_date,
                       COUNT(*)::BIGINT,
                       COALESCE(SUM(total_price), 0)
                FROM orders
                WHERE order_status = 'PAID'
                  AND paid_at >= :from AND paid_at < :to
                GROUP BY sale_date
                ORDER BY sale_date
                """)
                .setParameter("from", fromDt)
                .setParameter("to", toDt)
                .getResultList();

        return rows.stream().map(row -> {
            Object d = row[0];
            LocalDate date = d instanceof java.sql.Date
                    ? ((java.sql.Date) d).toLocalDate()
                    : (LocalDate) d;
            return DailySaleDto.builder()
                    .date(date)
                    .orderCount(((Number) row[1]).longValue())
                    .revenue(new BigDecimal(row[2].toString()))
                    .build();
        }).toList();
    }

    @Override
    @Transactional(readOnly = true)
    public List<TopProductDto> getTopProducts(LocalDate from, LocalDate to, int limit) {
        LocalDateTime fromDt = startOfDayUtc(from);
        LocalDateTime toDt   = startOfDayUtc(to.plusDays(1));

        List<Object[]> rows = em.createNativeQuery("""
                WITH lines AS (
                    SELECT po.product_id, po.quantity, po.unit_price, UPPER(COALESCE(po.product_type, pt.name)) AS type_name,
                           SUM(CASE WHEN UPPER(COALESCE(po.product_type, pt.name)) = 'SEGUNDOS' THEN po.quantity ELSE 0 END)
                               OVER (PARTITION BY po.order_id) AS mains,
                           SUM(CASE WHEN UPPER(COALESCE(po.product_type, pt.name)) = 'ENTRADAS' THEN po.quantity ELSE 0 END)
                               OVER (PARTITION BY po.order_id) AS starters,
                           SUM(CASE WHEN UPPER(COALESCE(po.product_type, pt.name)) = 'ENTRADAS' THEN po.quantity ELSE 0 END)
                               OVER (PARTITION BY po.order_id ORDER BY po.unit_price DESC, po.id) AS starters_so_far
                    FROM product_order po
                    JOIN orders o ON po.order_id = o.id
                    JOIN product p ON po.product_id = p.id
                    LEFT JOIN product_type pt ON p.product_type_id = pt.id
                    WHERE o.order_status = 'PAID'
                      AND o.paid_at >= :from AND o.paid_at < :to
                )
                -- Las entradas incluidas con un segundo no suman ingresos: solo se cobran
                -- las que exceden, empezando por las más caras (igual que el pedido)
                SELECT p.id,
                       p.name,
                       pt.name AS type_name,
                       SUM(l.quantity)::BIGINT AS total_qty,
                       COALESCE(SUM(l.unit_price * CASE
                           WHEN l.type_name = 'ENTRADAS' THEN
                               GREATEST(0, LEAST(l.quantity, l.starters - l.mains - (l.starters_so_far - l.quantity)))
                           ELSE l.quantity END), 0) AS total_revenue
                FROM lines l
                JOIN product p ON l.product_id = p.id
                LEFT JOIN product_type pt ON p.product_type_id = pt.id
                GROUP BY p.id, p.name, pt.name
                ORDER BY total_qty DESC
                LIMIT :limit
                """)
                .setParameter("from", fromDt)
                .setParameter("to", toDt)
                .setParameter("limit", limit)
                .getResultList();

        return rows.stream().map(row -> TopProductDto.builder()
                .productId(((Number) row[0]).longValue())
                .productName((String) row[1])
                .productTypeName((String) row[2])
                .totalQuantity(((Number) row[3]).longValue())
                .totalRevenue(new BigDecimal(row[4].toString()))
                .build()
        ).toList();
    }
}
