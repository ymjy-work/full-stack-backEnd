package dreamcloud.backend.Billing.model;

import dreamcloud.backend.Plan.model.Plan;

import java.time.LocalDateTime;

public record QuotaVO(
        Long planId,
        String planName,
        Integer planLevel,
        Long quotaLimit,
        Long quotaUsed,
        Long quotaRemaining,
        LocalDateTime periodStart,
        LocalDateTime periodEnd
) {
    public static QuotaVO from(QuotaPeriod entity, Plan plan){
        if(entity==null || plan==null) return null;
        return new QuotaVO(
                plan.getId(),
                plan.getName(),
                plan.getLevel(),
                entity.getQuotaLimit(),
                entity.getQuotaUsed(),
                entity.getQuotaLimit() - entity.getQuotaUsed(),
                entity.getPeriodStart(),
                entity.getPeriodEnd()
        );
    }
}
