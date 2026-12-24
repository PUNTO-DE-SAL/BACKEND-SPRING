package team.upao.dev.reports.service;

import team.upao.dev.reports.dto.DailySaleDto;
import team.upao.dev.reports.dto.SalesSummaryDto;
import team.upao.dev.reports.dto.TopProductDto;

import java.time.LocalDate;
import java.util.List;

public interface ReportService {
    SalesSummaryDto getSalesSummary(LocalDate from, LocalDate to);
    List<DailySaleDto> getDailySales(LocalDate from, LocalDate to);
    List<TopProductDto> getTopProducts(LocalDate from, LocalDate to, int limit);
}
