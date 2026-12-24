package team.upao.dev.vouchers.mapper;

import org.springframework.stereotype.Component;
import team.upao.dev.vouchers.dto.VoucherResponseDto;
import team.upao.dev.vouchers.model.VoucherModel;

import java.util.List;

@Component
public class VoucherMapper {
    public VoucherResponseDto toDto(VoucherModel voucherModel) {
        return VoucherResponseDto.builder()
                .id(voucherModel.getId())
                .series(voucherModel.getSeries())
                .number(voucherModel.getNumber())
                .voucherType(voucherModel.getVoucherType())
                .status(voucherModel.getStatus())
                .sunatMessage(voucherModel.getSunatMessage())
                .voidReason(voucherModel.getVoidReason())
                .customerDocument(voucherModel.getCustomerDocument())
                .customerName(voucherModel.getCustomerName())
                .issuedAt(voucherModel.getIssuedAt())
                .totalGravada(voucherModel.getTotalGravada())
                .totalIgv(voucherModel.getTotalIgv())
                .total(voucherModel.getTotal())
                .igvPercentage(voucherModel.getIgvPercentage())
                .currency(voucherModel.getCurrency() != null ? voucherModel.getCurrency().name() : "PEN")
                .observations(voucherModel.getObservations())
                .pdfUrl(voucherModel.getPdfUrl())
                .xmlUrl(voucherModel.getXmlUrl())
                .cdrUrl(voucherModel.getCdrUrl())
                .qrCodeString(voucherModel.getQrCodeString())
                .paymentId(voucherModel.getPaymentModel() != null ? voucherModel.getPaymentModel().getId() : null)
                .build();
    }

    public List<VoucherResponseDto> toDto(List<VoucherModel> voucherModels) {
        return voucherModels.stream()
                .map(this::toDto)
                .toList();
    }
}
