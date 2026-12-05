package dreamcloud.backend;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class BillingFlowTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private static final AtomicInteger IP_SEQ = new AtomicInteger(1);

    @Test
    void consumeKeepsQuotaAndLedgerConsistent() throws Exception {
        String token = register("flow_user");
        subscribe(token, 2L);

        for (int i = 0; i < 10; i++) {
            assertEquals(200, consume(token).get("code").asInt());
        }

        Long userId = userId("flow_user");
        assertEquals(100, quotaUsed(userId), "quota_used 应等于 10 次 × 10");
        assertEquals(10, usageCount(userId), "流水条数应等于消耗次数");
        assertEquals(100, usageSum(userId), "流水金额之和应与已用额度一致");
        assertEquals(1900, jdbcTemplate.queryForObject(
                        "select quota_remaining_after from usage_record where user_id = ? order by id desc limit 1",
                        Integer.class, userId),
                "流水里的剩余额度应与周期一致");

        JsonNode quota = quota(token);
        assertEquals(2000, quota.get("quotaLimit").asInt());
        assertEquals(100, quota.get("quotaUsed").asInt());
        assertEquals(1900, quota.get("quotaRemaining").asInt());
        assertTrue(quota.get("periodEnd").asString()
                        .matches("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}"),
                "JSON 时间应为 yyyy-MM-dd HH:mm:ss，实际: " + quota.get("periodEnd").asString());

        String stored = jdbcTemplate.queryForObject(
                "select period_end from quota_period where user_id = ? and period_end > NOW() " +
                        "order by period_start desc limit 1", String.class, userId);
        assertTrue(stored.matches("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}"),
                "数据库时间应为 yyyy-MM-dd HH:mm:ss，实际: " + stored);
    }

    @Test
    void upgradeRejectsInsufficientBalance() throws Exception {
        String token = register("balance_user");
        subscribe(token, 2L);

        // 升级 pro 通过等级检查，但余额不足
        JsonNode noBalance = objectMapper.readTree(mockMvc.perform(post("/billing/subscribe")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"planId\":3}"))
                .andExpect(status().isBadRequest())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertEquals(40001, noBalance.get("code").asInt());
    }

    @Test
    void concurrentUpgradeChargesOnlyOnce() throws Exception {
        String token = register("concurrent_user");
        Long userId = userId("concurrent_user");
        jdbcTemplate.update("update users set balance_cents = 10000 where id = ?", userId);

        int requestCount = 8;
        ExecutorService executor = Executors.newFixedThreadPool(requestCount);
        CountDownLatch ready = new CountDownLatch(requestCount);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<MvcResult>> futures = new ArrayList<>();

        try {
            for (int i = 0; i < requestCount; i++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    if (!start.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("等待并发开始超时");
                    }
                    return mockMvc.perform(post("/billing/subscribe")
                                    .header("Authorization", "Bearer " + token)
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content("{\"planId\":2}"))
                            .andReturn();
                }));
            }

            assertTrue(ready.await(5, TimeUnit.SECONDS), "并发请求未全部就绪");
            start.countDown();

            int successCount = 0;
            for (Future<MvcResult> future : futures) {
                MvcResult result = future.get(15, TimeUnit.SECONDS);
                int status = result.getResponse().getStatus();
                JsonNode body = objectMapper.readTree(
                        result.getResponse().getContentAsString(StandardCharsets.UTF_8));
                int code = body.get("code").asInt();

                if (status == 200 && code == 200) {
                    successCount++;
                } else {
                    assertTrue((status == 409 && code == 40902)
                                    || (status == 400 && code == 40003)
                                    || (status == 429 && code == 42900),
                            "并发失败响应不符合预期: HTTP " + status + ", body=" + body);
                }
            }

            assertEquals(1, successCount, "并发升级只能成功一次");
            assertEquals(8000L, jdbcTemplate.queryForObject(
                    "select balance_cents from users where id = ?", Long.class, userId),
                    "2000 分套餐只能扣款一次");
            assertEquals(2L, jdbcTemplate.queryForObject(
                    "select plan_id from users where id = ?", Long.class, userId));
            assertEquals(1, jdbcTemplate.queryForObject(
                    "select count(*) from quota_period where user_id = ? and period_end > NOW() and plan_id = 2",
                    Integer.class, userId), "只能存在一个有效的 plus 周期");
            assertEquals(2, jdbcTemplate.queryForObject(
                    "select count(*) from quota_period where user_id = ?", Integer.class, userId),
                    "应只有关闭的 free 周期和有效的 plus 周期");
            assertEquals(1, jdbcTemplate.queryForObject(
                    "select count(*) from subscription_record where user_id = ?", Integer.class, userId),
                    "只能写入一条订阅流水");
        } finally {
            start.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void consumeFailsWhenQuotaExhaustedAndWritesNoRecord() throws Exception {
        String token = register("quota_user");
        subscribe(token, 2L);
        Long userId = userId("quota_user");

        jdbcTemplate.update("update quota_period set quota_used = 1990 " +
                "where user_id = ? and period_end > NOW()", userId);

        assertEquals(200, consume(token).get("code").asInt());
        assertEquals(2000, quotaUsed(userId));

        JsonNode body = objectMapper.readTree(mockMvc.perform(post("/billing/consume")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"start_game\"}"))
                .andExpect(status().isBadRequest())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8));

        assertEquals(40002, body.get("code").asInt());
        assertEquals(1, usageCount(userId), "超额请求不应写入流水");
    }

    @Test
    void expiredPeriodWithAutoRenewOffFallsBackToFree() throws Exception {
        String token = register("renew_off_user");
        subscribe(token, 2L);
        Long userId = userId("renew_off_user");
        setBalance(userId, 5000L);
        updateAutoRenew(token, false);
        expireActivePeriods(userId);

        JsonNode quota = quota(token);
        assertEquals(100, quota.get("quotaLimit").asInt(), "应降级为 free 周期");
        assertEquals(0, quota.get("quotaUsed").asInt());
        assertEquals(1L, planId(userId), "plan_id 应降级为 free");
        assertEquals(5000L, balanceCents(userId), "未开启自动续费，不应扣款");
        assertEquals(1, subscriptionCount(userId), "降级不应写订阅流水");
        assertEquals(1, activePeriodCount(userId), "只能有一个有效周期");
    }

    @Test
    void expiredPeriodWithInsufficientBalanceFallsBackToFree() throws Exception {
        String token = register("renew_nobal_user");
        subscribe(token, 2L);
        Long userId = userId("renew_nobal_user");
        setBalance(userId, 1000L);
        updateAutoRenew(token, true);
        expireActivePeriods(userId);

        JsonNode quota = quota(token);
        assertEquals(100, quota.get("quotaLimit").asInt(), "余额不足应降级为 free 周期");
        assertEquals(1L, planId(userId), "plan_id 应降级为 free");
        assertEquals(1000L, balanceCents(userId), "余额不足时不应扣款");
        assertEquals(1, subscriptionCount(userId), "降级不应写订阅流水");
        assertEquals(1, activePeriodCount(userId), "只能有一个有效周期");
    }

    @Test
    void expiredPeriodWithEnoughBalanceRenewsPaidPlan() throws Exception {
        String token = register("renew_ok_user");
        subscribe(token, 2L);
        Long userId = userId("renew_ok_user");
        setBalance(userId, 5000L);
        updateAutoRenew(token, true);
        expireActivePeriods(userId);

        JsonNode quota = quota(token);
        assertEquals(2000, quota.get("quotaLimit").asInt(), "应续费为 plus 周期");
        assertEquals(0, quota.get("quotaUsed").asInt(), "新周期额度从 0 开始");
        assertEquals(2L, planId(userId));
        assertEquals(3000L, balanceCents(userId), "应扣一个 plus 周期费用 2000 分");
        assertEquals(2, subscriptionCount(userId), "续费应新增一条订阅流水");
        assertEquals(1, activePeriodCount(userId), "只能有一个有效周期");
        assertEquals(3, periodCount(userId), "free + 已过期 plus + 续费 plus");
    }

    @Test
    void concurrentConsumeOnExpiredPeriodCreatesSinglePeriod() throws Exception {
        String token = register("race_consume");
        Long userId = userId("race_consume");
        expireActivePeriods(userId);

        int requestCount = 8;
        ExecutorService executor = Executors.newFixedThreadPool(requestCount);
        CountDownLatch ready = new CountDownLatch(requestCount);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<MvcResult>> futures = new ArrayList<>();

        try {
            for (int i = 0; i < requestCount; i++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    if (!start.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("等待并发开始超时");
                    }
                    return mockMvc.perform(post("/billing/consume")
                                    .header("Authorization", "Bearer " + token)
                                    .contentType(MediaType.APPLICATION_JSON)
                                    .content("{\"action\":\"start_game\"}"))
                            .andReturn();
                }));
            }

            assertTrue(ready.await(5, TimeUnit.SECONDS), "并发请求未全部就绪");
            start.countDown();

            int successCount = 0;
            for (Future<MvcResult> future : futures) {
                MvcResult result = future.get(15, TimeUnit.SECONDS);
                JsonNode body = objectMapper.readTree(
                        result.getResponse().getContentAsString(StandardCharsets.UTF_8));
                if (result.getResponse().getStatus() == 200 && body.get("code").asInt() == 200) {
                    successCount++;
                } else {
                    fail("并发消耗不应失败: HTTP " + result.getResponse().getStatus() + ", body=" + body);
                }
            }

            assertEquals(requestCount, successCount, "8 次消耗应全部成功");
            assertEquals(1, activePeriodCount(userId), "只应创建一个新周期");
            assertEquals(2, periodCount(userId), "已过期 free + 新建的 free");
            assertEquals(80, quotaUsed(userId), "8 次 × 10 应全部计入同一周期");
            assertEquals(requestCount, usageCount(userId), "流水条数应等于成功次数");
        } finally {
            start.countDown();
            executor.shutdownNow();
        }
    }

    @Test
    void upgradeAfterPeriodExpiredSucceeds() throws Exception {
        String token = register("expired_upgrade");
        Long userId = userId("expired_upgrade");
        expireActivePeriods(userId);

        subscribe(token, 2L);

        assertEquals(2L, planId(userId));
        assertEquals(0L, balanceCents(userId), "注册赠送 2000 分，plus 扣 2000 分");
        assertEquals(1, activePeriodCount(userId), "应新建 plus 周期");
        assertEquals(2, periodCount(userId), "已过期 free + 新建 plus");
    }

    @Test
    void usageTrendAggregatesAndPadsMissingBuckets() throws Exception {
        String token = register("trend_user");
        Long userId = userId("trend_user");

        // 3 次消耗：今天 2 次，昨天 1 次（挪到昨天 12:00，
        // 保证在 day（24小时）窗口外、week/month 窗口内，边界稳定不受秒级差异影响）
        consume(token);
        consume(token);
        consume(token);
        Long lastRecordId = jdbcTemplate.queryForObject(
                "select max(id) from usage_record where user_id = ?", Long.class, userId);
        LocalDateTime yesterdayNoon = LocalDate.now().minusDays(1).atTime(12, 0);
        jdbcTemplate.update("update usage_record set create_time = ? where id = ?",
                Timestamp.valueOf(yesterdayNoon), lastRecordId);

        JsonNode day = usageTrend(token, "day");
        assertEquals("day", day.get("range").asString());
        assertEquals(24, day.get("points").size(), "day 窗口固定 24 个小时桶");
        // 昨天中午那条在 24 小时窗口之外，day 窗口只含今天的 2 次
        assertEquals(20, day.get("total").asInt(), "day 窗口只包含今天的 2 次 × 10");
        assertTrue(day.get("points").get(23).get("used").asInt() >= 20,
                "最后一个小时桶应包含今天的 2 次消耗");

        JsonNode week = usageTrend(token, "week");
        assertEquals(7, week.get("points").size(), "week 窗口固定 7 个天桶");
        assertEquals(30, week.get("total").asInt());

        JsonNode month = usageTrend(token, "month");
        assertEquals(12, month.get("points").size(), "month 窗口固定 12 个月桶");
        assertEquals(30, month.get("total").asInt());

        // 非法 range 返回 400
        mockMvc.perform(get("/billing/usage-trend")
                        .header("Authorization", "Bearer " + token)
                        .param("range", "year"))
                .andExpect(status().isBadRequest());
    }

    private String register(String username) throws Exception {
        String body = mockMvc.perform(post("/auth/register")
                        .with(distinctClientIp())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + username + "\",\"password\":\"123456\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);

        JsonNode json = objectMapper.readTree(body);
        assertEquals(200, json.get("code").asInt(), "注册失败: " + body);
        return json.get("data").get("token").asString();
    }

    private void subscribe(String token, Long planId) throws Exception {
        String body = mockMvc.perform(post("/billing/subscribe")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"planId\":" + planId + "}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);

        assertEquals(200, objectMapper.readTree(body).get("code").asInt(), "订阅失败: " + body);
    }

    private JsonNode consume(String token) throws Exception {
        String body = mockMvc.perform(post("/billing/consume")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"start_game\"}"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return objectMapper.readTree(body);
    }

    private JsonNode quota(String token) throws Exception {
        String body = mockMvc.perform(get("/billing/quota")
                        .header("Authorization", "Bearer " + token))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return objectMapper.readTree(body).get("data");
    }

    private JsonNode usageTrend(String token, String range) throws Exception {
        String body = mockMvc.perform(get("/billing/usage-trend")
                        .header("Authorization", "Bearer " + token)
                        .param("range", range))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return objectMapper.readTree(body).get("data");
    }

    private Long userId(String username) {
        return jdbcTemplate.queryForObject(
                "select id from users where username = ?", Long.class, username);
    }

    private Integer quotaUsed(Long userId) {
        return jdbcTemplate.queryForObject(
                "select quota_used from quota_period where user_id = ? and period_end > NOW() " +
                        "order by period_start desc limit 1", Integer.class, userId);
    }

    private Integer usageCount(Long userId) {
        return jdbcTemplate.queryForObject(
                "select count(*) from usage_record where user_id = ?", Integer.class, userId);
    }

    private Integer usageSum(Long userId) {
        return jdbcTemplate.queryForObject(
                "select coalesce(sum(amount), 0) from usage_record where user_id = ?", Integer.class, userId);
    }

    private Long balanceCents(Long userId) {
        return jdbcTemplate.queryForObject(
                "select balance_cents from users where id = ?", Long.class, userId);
    }

    private Long planId(Long userId) {
        return jdbcTemplate.queryForObject(
                "select plan_id from users where id = ?", Long.class, userId);
    }

    private Integer activePeriodCount(Long userId) {
        return jdbcTemplate.queryForObject(
                "select count(*) from quota_period where user_id = ? and period_end > NOW()",
                Integer.class, userId);
    }

    private Integer periodCount(Long userId) {
        return jdbcTemplate.queryForObject(
                "select count(*) from quota_period where user_id = ?", Integer.class, userId);
    }

    private Integer subscriptionCount(Long userId) {
        return jdbcTemplate.queryForObject(
                "select count(*) from subscription_record where user_id = ?", Integer.class, userId);
    }

    private void setBalance(Long userId, long cents) {
        jdbcTemplate.update("update users set balance_cents = ? where id = ?", cents, userId);
    }

    private void expireActivePeriods(Long userId) {
        jdbcTemplate.update("update quota_period set period_end = DATEADD('DAY', -1, NOW()) " +
                "where user_id = ? and period_end > NOW()", userId);
    }

    private void updateAutoRenew(String token, boolean autoRenew) throws Exception {
        String body = mockMvc.perform(put("/user/auto-renew")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"autoRenew\":" + autoRenew + "}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);

        JsonNode json = objectMapper.readTree(body);
        assertEquals(200, json.get("code").asInt(), "设置自动续费失败: " + body);
    }

    /**
     * 注册接口按来源 IP 限流，同一个测试进程里的用例共用一个 IP 会互相挤占额度，
     * 所以每次注册给一个不同的来源 IP，让各用例互不影响。
     */
    private RequestPostProcessor distinctClientIp() {
        return request -> {
            request.setRemoteAddr("10.0.0." + (IP_SEQ.getAndIncrement() % 250 + 1));
            return request;
        };
    }
}
