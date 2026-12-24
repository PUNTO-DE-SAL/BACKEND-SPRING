package team.upao.dev.vouchers.dto;

import java.math.BigDecimal;

/** problem dice qué falta para poder emitir; es null cuando enabled es true. */
public record BillingSettingsDto(boolean enabled, String problem, BigDecimal igvRate, String receiptSeries, String invoiceSeries) {}
