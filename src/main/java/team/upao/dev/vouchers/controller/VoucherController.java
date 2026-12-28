package team.upao.dev.vouchers.controller;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import java.util.List;
import team.upao.dev.common.dto.PaginationRequestDto;
import team.upao.dev.common.dto.PaginationResponseDto;
import team.upao.dev.vouchers.dto.BillingSettingsDto;
import team.upao.dev.vouchers.dto.IssueVoucherDto;
import team.upao.dev.vouchers.dto.VoidVoucherDto;
import team.upao.dev.vouchers.dto.VoucherFilterDto;
import team.upao.dev.vouchers.dto.VoucherResponseDto;
import team.upao.dev.vouchers.service.VoucherService;

@PreAuthorize("hasAnyRole('CAJERO','GERENTE','ADMINISTRADOR')")
@RestController
@RequestMapping("vouchers")
@RequiredArgsConstructor
public class VoucherController {
    private final VoucherService voucherService;

    @GetMapping
    public ResponseEntity<PaginationResponseDto<VoucherResponseDto>> findAll(PaginationRequestDto paginationRequestDto,
                                                                             VoucherFilterDto filter) {
        return ResponseEntity.ok(voucherService.findAll(paginationRequestDto, filter));
    }

    @GetMapping("/unresolved")
    public ResponseEntity<List<VoucherResponseDto>> unresolved() {
        return ResponseEntity.ok(voucherService.findUnresolved());
    }

    /** Todo el personal: el cobro necesita saber si se puede emitir. */
    @GetMapping("/settings")
    @PreAuthorize("isAuthenticated()")
    public ResponseEntity<BillingSettingsDto> settings() {
        return ResponseEntity.ok(voucherService.settings());
    }

    @PostMapping
    public ResponseEntity<VoucherResponseDto> issue(@RequestBody @Valid IssueVoucherDto request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(voucherService.issue(request));
    }

    @PostMapping("/{id}/refresh")
    public ResponseEntity<VoucherResponseDto> refresh(@PathVariable Long id) {
        return ResponseEntity.ok(voucherService.refresh(id));
    }

    @PostMapping("/{id}/void")
    @PreAuthorize("hasAnyRole('GERENTE','ADMINISTRADOR')")
    public ResponseEntity<VoucherResponseDto> voidVoucher(@PathVariable Long id, @RequestBody @Valid VoidVoucherDto request) {
        return ResponseEntity.ok(voucherService.voidVoucher(id, request.reason()));
    }
}
