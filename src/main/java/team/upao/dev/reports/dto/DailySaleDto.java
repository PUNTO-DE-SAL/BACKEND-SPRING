package team.upao.dev.reports.dto;

import lombok.Builder;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;

@Getter @Setter @Builder
public class DailySaleDto {
    private LocalDate date;
    private Long orderCount;
    private BigDecimal revenue;
}
