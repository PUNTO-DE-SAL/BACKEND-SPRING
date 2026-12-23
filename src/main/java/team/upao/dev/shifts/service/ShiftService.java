package team.upao.dev.shifts.service;

import team.upao.dev.common.dto.PaginationRequestDto;
import team.upao.dev.common.dto.PaginationResponseDto;
import team.upao.dev.shifts.dto.CloseShiftRequestDto;
import team.upao.dev.shifts.dto.OpenShiftRequestDto;
import team.upao.dev.shifts.dto.ShiftResponseDto;

import java.util.Optional;

public interface ShiftService {
    ShiftResponseDto open(OpenShiftRequestDto dto);
    ShiftResponseDto close(Long id, CloseShiftRequestDto dto);
    Optional<ShiftResponseDto> findCurrent();
    PaginationResponseDto<ShiftResponseDto> findAll(PaginationRequestDto paginationRequestDto);
}
