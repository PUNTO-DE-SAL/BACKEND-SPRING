package team.upao.dev.shifts.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotNull;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;

@Getter @Setter
public class OpenShiftRequestDto {

    @NotNull
    private Long employeeId;

    @NotNull
    @DecimalMin("0.00")
    private BigDecimal initialAmount;

    private String notes;
}
