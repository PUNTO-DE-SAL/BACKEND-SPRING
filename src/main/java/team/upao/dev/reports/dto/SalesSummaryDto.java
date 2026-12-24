package team.upao.dev.reports.dto;

import lombok.Builder;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;

@Getter @Setter @Builder
public class SalesSummaryDto {
    private BigDecimal totalRevenue;
    private Long totalOrders;
    private BigDecimal averageTicket;
    private Long totalCashOrders;
    private Long totalWalletOrders;
    private BigDecimal totalCashRevenue;
    private BigDecimal totalWalletRevenue;
}
