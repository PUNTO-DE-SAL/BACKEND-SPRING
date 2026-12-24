package team.upao.dev.vouchers.service;

import team.upao.dev.common.dto.PaginationRequestDto;
import team.upao.dev.common.dto.PaginationResponseDto;
import team.upao.dev.vouchers.dto.BillingSettingsDto;
import team.upao.dev.vouchers.dto.IssueVoucherDto;
import team.upao.dev.vouchers.dto.VoucherFilterDto;
import team.upao.dev.vouchers.dto.VoucherResponseDto;

import java.util.List;

public interface VoucherService {
    PaginationResponseDto<VoucherResponseDto> findAll(PaginationRequestDto paginationRequestDto, VoucherFilterDto filter);

    BillingSettingsDto settings();

    /** Los que nadie resolverá solo: sin confirmar en Nubefact o rechazados sin reemplazo. */
    List<VoucherResponseDto> findUnresolved();

    /** Emite la boleta o factura de un pago. Si Nubefact no responde, queda PENDING y se resuelve con refresh. */
    VoucherResponseDto issue(IssueVoucherDto request);

    /** Consulta el estado; si nunca llegó a Nubefact, lo vuelve a enviar con el mismo número. */
    VoucherResponseDto refresh(Long id);

    VoucherResponseDto voidVoucher(Long id, String reason);

    /** Actualiza los que esperan a SUNAT. No reenvía: eso lo decide una persona. */
    void refreshWaiting();
}
