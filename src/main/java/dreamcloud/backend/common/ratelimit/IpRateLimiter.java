package dreamcloud.backend.common.ratelimit;

import dreamcloud.backend.common.exception.BusinessException;
import dreamcloud.backend.common.exception.ErrorCode;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Deque;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;

/**
 * 按 key（场景+IP）做滑动窗口限流：窗口内超过允许次数直接拒绝。
 * 单机内存实现，够挡脚本爆破；多实例部署后同一 IP 的请求可能分散到不同实例，
 * 届时要换成 Redis 计数才能在实例间共享这个状态。
 */
@Component
public class IpRateLimiter {

    private final ConcurrentHashMap<String, Deque<Long>> records = new ConcurrentHashMap<>();

    private static final long INACTIVE_MILLIS = 10 * 60 * 1000L;

    public void checkLimit(String key, long windowMillis, int maxAttempts) {
        long now = System.currentTimeMillis();
        Deque<Long> queue = records.computeIfAbsent(key, k -> new ConcurrentLinkedDeque<>());

        synchronized (queue) {
            while (!queue.isEmpty() && now - queue.peekFirst() > windowMillis) {
                queue.pollFirst();
            }
            if (queue.size() >= maxAttempts) {
                throw new BusinessException(ErrorCode.TOO_MANY_REQUESTS);
            }
            queue.addLast(now);
        }
    }

    /**
     * 清理长期不活跃的 key，避免攻击者换 IP 刷了一轮之后 Map 无限堆积旧记录。
     */
    @Scheduled(fixedDelay = INACTIVE_MILLIS)
    public void cleanup() {
        long now = System.currentTimeMillis();
        records.forEach((key, queue) -> {
            synchronized (queue) {
                while (!queue.isEmpty() && now - queue.peekFirst() > INACTIVE_MILLIS) {
                    queue.pollFirst();
                }
                if (queue.isEmpty()) {
                    records.remove(key, queue);
                }
            }
        });
    }
}
