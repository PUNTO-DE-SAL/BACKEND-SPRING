package team.upao.dev.shifts.dto;

import lombok.Builder;
import lombok.Getter;
import lombok.Setter;
import team.upao.dev.shifts.enums.ShiftStatus;

import java.math.BigDecimal;
import java.time.Instant;

@Getter @Setter @Builder
public class ShiftResponseDto {
    private Long id;
    private Long employeeId;
    private String employeeName;
    private Instant openedAt;
    private Instant closedAt;
    private BigDecimal initialAmount;
    private BigDecimal finalAmount;
    private BigDecimal expectedAmount;
    private BigDecimal difference;
    private ShiftStatus status;
    private String notes;
    private Instant createdAt;
}
