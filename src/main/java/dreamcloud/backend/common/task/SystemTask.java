package dreamcloud.backend.common.task;

import dreamcloud.backend.Billing.BillingService;
import dreamcloud.backend.common.ratelimit.IpRateLimiter;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 全部定时任务统一在这里声明和调度；具体清理/结算逻辑留在各自归属的 Service 里，
 * 这里只负责"什么时候触发"。
 */
@Component
@RequiredArgsConstructor
public class SystemTask {
    private final BillingService billingService;
    private final IpRateLimiter ipRateLimiter;

    @Scheduled(fixedDelay = 24*60*60*1000L)
    public void clearExpiredPeriod(){
        billingService.settleExpiredPeriods();
    }

    @Scheduled(fixedDelay = IpRateLimiter.INACTIVE_MILLIS)
    public void cleanupIpRateLimiter(){
        ipRateLimiter.cleanup();
    }

}
