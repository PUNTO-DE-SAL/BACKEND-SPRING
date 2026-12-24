package team.upao.dev.shifts.mapper;

import org.springframework.stereotype.Component;
import team.upao.dev.shifts.dto.ShiftResponseDto;
import team.upao.dev.shifts.model.ShiftModel;

import java.util.List;

@Component
public class ShiftMapper {

    public ShiftResponseDto toDto(ShiftModel model) {
        if (model == null) return null;
        String employeeName = model.getEmployee() != null
                ? model.getEmployee().getName() + " " + (model.getEmployee().getLastname() != null ? model.getEmployee().getLastname() : "")
                : "";
        return ShiftResponseDto.builder()
                .id(model.getId())
                .employeeId(model.getEmployee() != null ? model.getEmployee().getId() : null)
                .employeeName(employeeName.trim())
                .openedAt(model.getOpenedAt())
                .closedAt(model.getClosedAt())
                .initialAmount(model.getInitialAmount())
                .finalAmount(model.getFinalAmount())
                .expectedAmount(model.getExpectedAmount())
                .difference(model.getDifference())
                .status(model.getStatus())
                .notes(model.getNotes())
                .createdAt(model.getCreatedAt())
                .build();
    }

    public List<ShiftResponseDto> toDto(List<ShiftModel> models) {
        return models.stream().map(this::toDto).toList();
    }
}
