package team.upao.dev.vouchers.config;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import team.upao.dev.common.utils.BusinessTime;
import team.upao.dev.vouchers.enums.IgvPlan;
import team.upao.dev.vouchers.enums.VoucherType;

import java.math.BigDecimal;
import java.util.Arrays;

/** Un error de configuración apaga la emisión y dice qué falta, pero no impide que el restaurante venda. */
@Slf4j
@Component
public class BillingSettings {
    private final String receiptSeries;
    private final String invoiceSeries;
    private final int receiptStart;
    private final int invoiceStart;
    private final IgvPlan igvPlan;
    private final String problem;

    public BillingSettings(@Value("${app.billing.enabled:false}") boolean enabled,
                           @Value("${app.billing.igv:}") String igv,
                           @Value("${app.billing.receipt-series:}") String receiptSeries,
                           @Value("${app.billing.invoice-series:}") String invoiceSeries,
                           @Value("${app.billing.receipt-start:1}") String receiptStart,
                           @Value("${app.billing.invoice-start:1}") String invoiceStart,
                           @Value("${nubefact.api.url:}") String url,
                           @Value("${nubefact.api.token:}") String token) {
        this.receiptSeries = receiptSeries.trim().toUpperCase();
        this.invoiceSeries = invoiceSeries.trim().toUpperCase();
        this.receiptStart = startNumber(receiptStart);
        this.invoiceStart = startNumber(invoiceStart);
        this.igvPlan = Arrays.stream(IgvPlan.values())
                .filter(plan -> plan.name().equalsIgnoreCase(igv.trim())).findFirst().orElse(null);
        this.problem = findProblem(enabled, url, token);
        if (enabled && problem != null) log.error("Facturación electrónica apagada: {}", problem);
    }

    private String findProblem(boolean enabled, String url, String token) {
        if (!enabled) return "La facturación electrónica no está activada";
        if (igvPlan == null) return "Falta BILLING_IGV: GENERAL, RESTAURANTE_MYPE, EXONERADO o INAFECTO";
        if (!receiptSeries.matches("B[A-Z0-9]{3}")) return "BILLING_RECEIPT_SERIES debe tener 4 caracteres y empezar con B";
        // Sin serie de facturas solo se emiten boletas
        if (!invoiceSeries.isEmpty() && !invoiceSeries.matches("F[A-Z0-9]{3}")) return "BILLING_INVOICE_SERIES debe tener 4 caracteres y empezar con F";
        if (receiptStart < 1 || invoiceStart < 1) return "BILLING_RECEIPT_START y BILLING_INVOICE_START deben ser números desde 1";
        if (!url.trim().startsWith("http") || token.isBlank()) return "Faltan NUBEFACT_API_URL o NUBEFACT_API_TOKEN";
        return null;
    }

    private static int startNumber(String value) {
        try {
            return value.isBlank() ? 1 : Integer.parseInt(value.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    public boolean isEnabled() {
        return problem == null;
    }

    public String getProblem() {
        return problem;
    }

    public void requireEnabled() {
        if (problem != null) throw new IllegalStateException(problem);
    }

    /** Nulo si no está configurado: así no se puede emitir. */
    public IgvPlan igvPlan() {
        return igvPlan;
    }

    /** Tasa de hoy, en porcentaje; 0 si se vende sin IGV o no está configurado. */
    public BigDecimal igvRate() {
        return igvPlan == null ? BigDecimal.ZERO.setScale(2) : igvPlan.rateOn(BusinessTime.today());
    }

    public String series(VoucherType type) {
        return type == VoucherType.INVOICE ? invoiceSeries : receiptSeries;
    }

    public int startNumber(VoucherType type) {
        return type == VoucherType.INVOICE ? invoiceStart : receiptStart;
    }
}
