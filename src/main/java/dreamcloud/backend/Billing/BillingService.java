package dreamcloud.backend.Billing;

import dreamcloud.backend.Billing.model.*;
import dreamcloud.backend.Plan.PlanConstants;
import dreamcloud.backend.Plan.PlanMapper;
import dreamcloud.backend.Plan.model.Plan;
import dreamcloud.backend.User.UserMapper;
import dreamcloud.backend.common.context.UserContext;
import dreamcloud.backend.common.exception.BusinessException;
import dreamcloud.backend.common.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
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

    private  final static int PERIOD_DAYS = 30;

    @Transactional(rollbackFor = Exception.class)
    public QuotaVO upgradePlan(SubscribeDTO dto){
        // 校验订阅合法性
        Plan targetPlan = planMapper.findById(dto.planId());
        if(targetPlan == null){
            throw new BusinessException(ErrorCode.NOT_FOUND_PLAN);
        }
        Long userId = UserContext.getUserId();
        //注意currentPeriod涉及检查兜底套餐升级/续费避免突出就使用mapper查询当前套餐
        QuotaPeriod currPeriod = quotaPeriodMapper.findCurrent(userId);
        if(currPeriod == null){
            throw new BusinessException(ErrorCode.NOT_FOUND);
        }
        Plan currPlan = planMapper.findById(currPeriod.getPlanId());
        if(targetPlan.getLevel() < currPlan.getLevel()){
            throw new BusinessException(ErrorCode.PLAN_NOT_UPGRADABLE);
        }
        // 同级且目标是免费套餐：禁止借续费接口重复领取免费额度，真正的同级付费续费放行
        if(targetPlan.getLevel() == currPlan.getLevel()
                && PlanConstants.FREE_PLAN_NAME.equals(targetPlan.getName())){
            throw new BusinessException(ErrorCode.PLAN_NOT_UPGRADABLE, "免费套餐不支持通过订阅重复领取额度");
        }

        // 结束当前周期并且新建新订阅周期
        int row1 = quotaPeriodMapper.updatePeriodEndCAS(currPeriod.getId(),LocalDateTime.now(),currPeriod.getPeriodEnd());
        if (row1 !=1){
            throw new BusinessException(ErrorCode.ALREADY_SUBSCRIBED);
        }
        QuotaPeriod newPeriod = createPeriod(userId,targetPlan);

        // 同级付费套餐走到这里即视为续费，流程与升级一致：关闭旧周期、按新周期重置额度、正常扣款
//        更新余额和用户冗余plan_id
        int row2 = userMapper.updateBalance(userId, Long.valueOf(-targetPlan.getPriceCents()));
        if(row2!=1){
            throw new BusinessException(ErrorCode.INSUFFICIENT_BALANCE);
        }
        userMapper.updatePlan(userId,targetPlan.getId());

        //记录订单
        recordSubscription(targetPlan, newPeriod);

        return QuotaVO.from(newPeriod);
    }

    public QuotaVO quota(Long userId){
        return QuotaVO.from(currentPeriod(userId));
    }

    @Transactional(rollbackFor = Exception.class)
    public QuotaVO consume(ConsumeDTO dto){
        //TODO mock测试扣除额度后面换实际的业务
        Long cost = Long.valueOf("10");
        Long userId = UserContext.getUserId();

        // TODO 扣减时需校验周期仍然有效，避免订阅并发关闭旧周期后扣错周期
        QuotaPeriod curr = currentPeriod(userId);
        if (curr == null) {
            throw new BusinessException(ErrorCode.INSUFFICIENT_QUOTA);
        }

        //判断和扣减由数据库在同一条语句里完成
        int rows = quotaPeriodMapper.addUsed(curr.getId(), cost);
        if (rows == 0) {
            throw new BusinessException(ErrorCode.INSUFFICIENT_QUOTA);
        }

        //扣减成功后重新读取，避免用旧快照计算剩余
        QuotaPeriod updated = quotaPeriodMapper.findCurrent(userId);
        recordUsage(userId, updated, cost, dto.action());

        return QuotaVO.from(updated);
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

    private void recordSubscription(Plan targetPlan, QuotaPeriod newPeriod) {
        SubscriptionRecord subscriptionRecord = new SubscriptionRecord();
        subscriptionRecord.setPriceCents(targetPlan.getPriceCents());
        subscriptionRecord.setCreateTime(LocalDateTime.now());
        subscriptionRecord.setUserId(UserContext.getUserId());
        subscriptionRecord.setPeriodId(newPeriod.getId());
        subscriptionRecord.setPlanId(targetPlan.getId());
        subscriptionRecord.setBalanceAfter(userMapper.findById(UserContext.getUserId()).getBalanceCents());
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
        quotaPeriod.setPeriodEnd(LocalDateTime.now().plusDays(PERIOD_DAYS));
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
                log.error("定期结算用户周期失败，用户id = {}", userId);
            }
        }
    }

    /**
     * 包一层引用计数的 ReentrantLock：同一个 userId 并发进入时复用同一把锁，
     * 计数归零（没有线程再持有/等待这把锁）时随之从 map 里移除，避免 userLocks 无限增长。
     */
    private static final class CountingLock {
        private final ReentrantLock lock = new ReentrantLock();
        private final AtomicInteger refCount = new AtomicInteger(0);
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

                Plan currPlan = planMapper.findById(userMapper.findById(userId).getPlanId());
                boolean isFree = PlanConstants.FREE_PLAN_NAME.equals(currPlan.getName());
                boolean paidSuccess = !isFree && userMapper.updateBalance(userId, -currPlan.getPriceCents()) == 1;

                Plan renewalPlan = (isFree || paidSuccess) ? currPlan : planMapper.findByName(PlanConstants.FREE_PLAN_NAME);

                if (!renewalPlan.getId().equals(currPlan.getId())) {
                    userMapper.updatePlan(userId, renewalPlan.getId());
                }

                QuotaPeriod newPeriod = createPeriod(userId, renewalPlan);
                if (paidSuccess) {
                    recordSubscription(renewalPlan, newPeriod);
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
