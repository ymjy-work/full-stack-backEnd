package dreamcloud.backend.Billing;

import dreamcloud.backend.Billing.model.*;
import dreamcloud.backend.Plan.PlanConstants;
import dreamcloud.backend.Plan.PlanMapper;
import dreamcloud.backend.Plan.model.Plan;
import dreamcloud.backend.User.UserMapper;
import dreamcloud.backend.User.model.User;
import dreamcloud.backend.common.context.UserContext;
import dreamcloud.backend.common.exception.BusinessException;
import dreamcloud.backend.common.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;

@Slf4j
@Service
@RequiredArgsConstructor
public class BillingService {
    private final SubscriptionRecordMapper subscriptionRecordMapper;
    private final PlanMapper planMapper;
    private final UserMapper userMapper;
    private final QuotaPeriodMapper quotaPeriodMapper;
    private final UsageRecordMapper usageRecordMapper;
    private final ConcurrentHashMap<Long, CountingLock> userLocks = new ConcurrentHashMap<>();
    private final TransactionTemplate transactionTemplate;
    /**
     * 包一层引用计数的 ReentrantLock：同一个 userId 并发进入时复用同一把锁，
     * 计数归零（没有线程再持有/等待这把锁）时随之从 map 里移除，避免 userLocks 无限增长。
     */
    private static final class CountingLock {
        private final ReentrantLock lock = new ReentrantLock();
        private final AtomicInteger refCount = new AtomicInteger(0);
    }

    public QuotaVO upgradePlan(SubscribeDTO dto){
        // 校验订阅合法性
        User user = userMapper.findById(UserContext.getUserId());
        if(user == null){
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        Plan targetPlan = planMapper.findById(dto.planId());
        if(targetPlan == null || targetPlan.getStatus() == 0){
            throw new BusinessException(ErrorCode.NOT_FOUND_PLAN);
        }
        QuotaPeriod currPeriod = quotaPeriodMapper.findCurrent(user.getId());
        Plan currPlan = planMapper.findById(currPeriod != null ? currPeriod.getPlanId() : user.getPlanId());
        if(currPlan == null){
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        if(targetPlan.getLevel() <= currPlan.getLevel()){
            throw new BusinessException(ErrorCode.PLAN_NOT_UPGRADABLE);
        }

        CountingLock countingLock = userLocks.compute(user.getId(),(k,v)->{
            if (v==null){
                v = new CountingLock();
            }
            v.refCount.incrementAndGet();
            return v;
        });

        boolean acquired = false;
        try {
            acquired = countingLock.lock.tryLock();
            if (!acquired){
                throw new BusinessException(ErrorCode.TOO_MANY_REQUESTS);
            }
        return  transactionTemplate.execute(status -> {
                // upgradePlan 只处理严格升级；同级或降级一律拒绝，续费由 currentPeriod 处理
                if (currPeriod!=null){
                    // 结束当前周期并且新建新订阅周期
                    int row1 = quotaPeriodMapper.updatePeriodEndCAS(currPeriod.getId(),LocalDateTime.now(),currPeriod.getPeriodEnd());
                    if (row1 !=1){
                        throw new BusinessException(ErrorCode.ALREADY_SUBSCRIBED);
                    }
                }
                QuotaPeriod newPeriod = createPeriod(user.getId(),targetPlan);

                // 更新余额和用户冗余plan_id
                int row2 = userMapper.updateBalance(user.getId(), Long.valueOf(-targetPlan.getPriceCents()));
                if(row2!=1){
                    throw new BusinessException(ErrorCode.INSUFFICIENT_BALANCE);
                }
                userMapper.updatePlan(user.getId(),targetPlan.getId());

                //记录订单
                recordSubscription(user.getId(), targetPlan, newPeriod);

                return QuotaVO.from(newPeriod, targetPlan);
            });
        }finally {
            if (acquired){
                countingLock.lock.unlock();
            }
            userLocks.compute(user.getId(),(k,v)->{
                if (v == countingLock && v.refCount.decrementAndGet() == 0){
                    return null;
                }
                return v;
            });
        }

    }

    public QuotaVO quota(Long userId){
        QuotaPeriod period = currentPeriod(userId);
        return QuotaVO.from(period, planMapper.findById(period.getPlanId()));
    }

    /**
     * 按日/周/月聚合当前用户的消耗流水为折线图数据。
     * day → 最近24小时，一小时一桶；week → 最近7天，一天一桶；month → 最近12月，一月一桶。
     * SQL 只按时间窗口查流水，归桶累加全部在 Java 侧完成，没有流水的桶补零，保证 points 数量固定。
     */
    public UsageTrendVO usageTrend(String range) {
        TrendWindow window = resolveTrendWindow(range);
        Long userId = UserContext.getUserId();

        // 桶序号 -> 该桶消耗量，先累加流水再补零
        long[] usedByBucketIndex = new long[window.bucketCount()];
        long total = 0;
        List<UsageRecord> records = usageRecordMapper.findInRange(userId, window.from(), window.to());
        for (UsageRecord record : records) {
            long between = window.bucketWidth().between(window.from(), record.getCreateTime());
            if (between < 0 || between >= window.bucketCount()) {
                continue;
            }
            usedByBucketIndex[(int) between] += record.getAmount();
            total += record.getAmount();
        }

        List<UsageTrendPointVO> points = new ArrayList<>(window.bucketCount());
        LocalDateTime bucketStart = window.from();
        for (int i = 0; i < window.bucketCount(); i++) {
            points.add(new UsageTrendPointVO(bucketStart, usedByBucketIndex[i]));
            bucketStart = window.bucketWidth().addTo(bucketStart, 1);
        }

        return new UsageTrendVO(range, total, points);
    }

    private TrendWindow resolveTrendWindow(String range) {
        LocalDateTime now = LocalDateTime.now();
        return switch (range) {
            case "day" -> new TrendWindow(
                    now.minusHours(23).truncatedTo(ChronoUnit.HOURS),
                    now.plusHours(1).truncatedTo(ChronoUnit.HOURS),
                    ChronoUnit.HOURS, 24);
            case "week" -> new TrendWindow(
                    now.minusDays(6).toLocalDate().atStartOfDay(),
                    now.plusDays(1).toLocalDate().atStartOfDay(),
                    ChronoUnit.DAYS, 7);
            case "month" -> new TrendWindow(
                    now.minusMonths(11).toLocalDate().withDayOfMonth(1).atStartOfDay(),
                    now.plusMonths(1).toLocalDate().withDayOfMonth(1).atStartOfDay(),
                    ChronoUnit.MONTHS, 12);
            default -> throw new BusinessException(ErrorCode.BAD_REQUEST);
        };
    }

    /**
     * 一个统计窗口的四要素：起点、终点、桶宽、桶数。
     */
    private record TrendWindow(LocalDateTime from,
                                LocalDateTime to,
                                TemporalUnit bucketWidth,
                                int bucketCount) {
    }


    public QuotaVO consume(ConsumeDTO dto){
        //TODO mock测试扣除额度后面换实际的业务
        Long cost = Long.valueOf("10");
        Long userId = UserContext.getUserId();

        QuotaPeriod curr = currentPeriod(userId);
        return transactionTemplate.execute(status -> {
            int rows = quotaPeriodMapper.addUsed(curr.getId(), cost);
            if (rows == 0) {
                throw new BusinessException(ErrorCode.INSUFFICIENT_QUOTA);
            }

            QuotaPeriod updated = quotaPeriodMapper.findCurrent(userId);
            recordUsage(userId, updated, cost, dto.action());

            return QuotaVO.from(updated, planMapper.findById(updated.getPlanId()));
        });
    }

    private void recordUsage(Long userId, QuotaPeriod period, Long amount, String reason) {
        UsageRecord usageRecord = new UsageRecord();
        usageRecord.setAmount(amount);
        usageRecord.setPeriodId(period.getId());
        usageRecord.setQuotaRemainingAfter(Long.valueOf(period.getQuotaLimit() - period.getQuotaUsed()));
        usageRecord.setReason(reason);
        usageRecord.setRefId(null);
        usageRecord.setUserId(userId);
        usageRecord.setCreateTime(LocalDateTime.now());
        usageRecordMapper.insert(usageRecord);
    }

    private void recordSubscription(Long userId, Plan targetPlan, QuotaPeriod newPeriod) {
        SubscriptionRecord subscriptionRecord = new SubscriptionRecord();
        subscriptionRecord.setPriceCents(targetPlan.getPriceCents());
        subscriptionRecord.setCreateTime(LocalDateTime.now());
        subscriptionRecord.setUserId(userId);
        subscriptionRecord.setPeriodId(newPeriod.getId());
        subscriptionRecord.setPlanId(targetPlan.getId());
        subscriptionRecord.setBalanceAfter(userMapper.findById(userId).getBalanceCents());
        subscriptionRecordMapper.insert(subscriptionRecord);
    }

    public QuotaPeriod createPeriod(Long userId,Plan plan){
        QuotaPeriod quotaPeriod = new QuotaPeriod();
        quotaPeriod.setUserId(userId);
        quotaPeriod.setPlanId(plan.getId());
        quotaPeriod.setQuotaLimit(plan.getMonthlyQuota());
        quotaPeriod.setQuotaUsed(Long.valueOf("0"));
        quotaPeriod.setCreateTime(LocalDateTime.now());
        quotaPeriod.setPeriodStart(LocalDateTime.now());
        quotaPeriod.setPeriodEnd(LocalDateTime.now().plusDays(PlanConstants.PERIOD_DAYS));
        quotaPeriodMapper.insert(quotaPeriod);
        return quotaPeriod;
    }

    /**
     * 批量结算已过期周期的用户：逐个走 currentPeriod 完成续费或降级，单个用户失败不影响其他用户。
     */
    public void settleExpiredPeriods() {
        List<Long> expiredUserIds = quotaPeriodMapper.findExpiredPeriods();
        for (Long userId : expiredUserIds) {
            try {
                currentPeriod(userId);
            } catch (Exception e) {
                log.error("定期结算用户周期失败，用户id = {}", userId, e);
            }
        }
    }

    public QuotaPeriod currentPeriod(Long userId) {
        QuotaPeriod curr = quotaPeriodMapper.findCurrent(userId);
        if (curr != null) {
            return curr;
        }

        CountingLock countingLock = userLocks.compute(userId, (k, v) -> {
            if (v == null) {
                v = new CountingLock();
            }
            v.refCount.incrementAndGet();
            return v;
        });
        countingLock.lock.lock();
        try {
            return transactionTemplate.execute(status -> {
                QuotaPeriod latest = quotaPeriodMapper.findCurrent(userId);
                if (latest != null) {
                    return latest;
                }

                User user = userMapper.findById(userId);
                if (user == null) {
                    throw new BusinessException(ErrorCode.NOT_FOUND);
                }
                Plan currPlan = planMapper.findById(user.getPlanId());
                if (currPlan == null) {
                    throw new BusinessException(ErrorCode.NOT_FOUND);
                }
                boolean isFree = PlanConstants.FREE_PLAN_NAME.equals(currPlan.getName());
                boolean wantsRenew = !isFree && Boolean.TRUE.equals(user.getAutoRenew());
                boolean paidSuccess = wantsRenew && userMapper.updateBalance(userId, -currPlan.getPriceCents()) == 1;

                Plan renewalPlan = (isFree || paidSuccess) ? currPlan : planMapper.findByName(PlanConstants.FREE_PLAN_NAME);
                if (renewalPlan == null) {
                    throw new BusinessException(ErrorCode.NOT_FOUND_PLAN);
                }

                if (!renewalPlan.getId().equals(currPlan.getId())) {
                    userMapper.updatePlan(userId, renewalPlan.getId());
                }

                QuotaPeriod newPeriod = createPeriod(userId, renewalPlan);
                if (paidSuccess) {
                    recordSubscription(userId, renewalPlan, newPeriod);
                }
                return newPeriod;
            });
        } finally {
            countingLock.lock.unlock();
            // compute 对同一 key 的调用互斥，"判断计数归零"和"移除"由此成为同一个不可分割的动作，
            // 不会出现"刚判断完归零，又有新线程拿到这把锁"的竞态
            userLocks.compute(userId, (k, v) -> {
                if (v == countingLock && v.refCount.decrementAndGet() == 0) {
                    return null;
                }
                return v;
            });
        }
    }
}
