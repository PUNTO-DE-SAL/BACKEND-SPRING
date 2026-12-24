package team.upao.dev.payments.dto;

import team.upao.dev.vouchers.enums.VoucherStatus;
import team.upao.dev.vouchers.enums.VoucherType;
import team.upao.dev.vouchers.model.VoucherModel;

/** Último comprobante de un pago. Si está REJECTED o VOIDED se puede emitir otro. */
public record PaymentVoucherDto(Long id, String series, String number, VoucherType voucherType, VoucherStatus status, String pdfUrl) {
    public static PaymentVoucherDto of(VoucherModel voucher) {
        return new PaymentVoucherDto(voucher.getId(), voucher.getSeries(), voucher.getNumber(),
                voucher.getVoucherType(), voucher.getStatus(), voucher.getPdfUrl());
    }
}
