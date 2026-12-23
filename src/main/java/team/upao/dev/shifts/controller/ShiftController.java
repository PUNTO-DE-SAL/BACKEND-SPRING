package team.upao.dev.shifts.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import team.upao.dev.common.dto.PaginationRequestDto;
import team.upao.dev.common.dto.PaginationResponseDto;
import team.upao.dev.shifts.dto.CloseShiftRequestDto;
import team.upao.dev.shifts.dto.OpenShiftRequestDto;
import team.upao.dev.shifts.dto.ShiftResponseDto;
import team.upao.dev.shifts.service.ShiftService;

@PreAuthorize("hasAnyRole('CAJERO','GERENTE','ADMINISTRADOR')")
@RestController
@RequiredArgsConstructor
@RequestMapping("shifts")
public class ShiftController {

    private final ShiftService shiftService;

    @PostMapping("/open")
    public ResponseEntity<ShiftResponseDto> open(@RequestBody @Valid OpenShiftRequestDto dto) {
        return ResponseEntity.status(HttpStatus.CREATED).body(shiftService.open(dto));
    }

    @PatchMapping("/{id}/close")
    public ResponseEntity<ShiftResponseDto> close(@PathVariable Long id,
                                                   @RequestBody @Valid CloseShiftRequestDto dto) {
        return ResponseEntity.ok(shiftService.close(id, dto));
    }

    @GetMapping("/current")
    public ResponseEntity<ShiftResponseDto> findCurrent() {
        return shiftService.findCurrent()
                .map(ResponseEntity::ok)
                .orElse(ResponseEntity.noContent().build());
    }

    @GetMapping
    public ResponseEntity<PaginationResponseDto<ShiftResponseDto>> findAll(
            @ModelAttribute @Valid PaginationRequestDto paginationRequestDto) {
        return ResponseEntity.ok(shiftService.findAll(paginationRequestDto));
    }
}
