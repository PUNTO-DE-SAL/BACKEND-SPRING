package team.upao.dev.vouchers.service;

import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration
@EnableScheduling
@RequiredArgsConstructor
public class VoucherRefreshJob {
    private final VoucherService voucherService;

    @Scheduled(initialDelayString = "PT5M", fixedDelayString = "PT15M")
    public void refreshWaiting() {
        voucherService.refreshWaiting();
    }
}
