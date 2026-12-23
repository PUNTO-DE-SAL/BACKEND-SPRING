package team.upao.dev.reports.dto;

import lombok.Builder;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;

@Getter @Setter @Builder
public class TopProductDto {
    private Long productId;
    private String productName;
    private String productTypeName;
    private Long totalQuantity;
    private BigDecimal totalRevenue;
}
