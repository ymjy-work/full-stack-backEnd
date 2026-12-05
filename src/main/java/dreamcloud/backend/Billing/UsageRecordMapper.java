package dreamcloud.backend.Billing;

import dreamcloud.backend.Billing.model.UsageRecord;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDateTime;
import java.util.List;

public interface UsageRecordMapper {
    @Insert("insert into usage_record (user_id, period_id, amount, quota_remaining_after, reason, ref_id) "
    +"values (#{userId},#{periodId},#{amount},#{quotaRemainingAfter},#{reason},#{refId})")
    int insert(UsageRecord usageRecord);

    /**
     * 查出窗口内的全部消耗流水，聚合到桶的动作在 Java 侧完成。
     * 不在 SQL 里用 DATE_FORMAT 做桶格式化：那是 MySQL 方言函数，H2 等其它库没有，
     * 统计窗口最多 7 天数据，Java 聚合没有性能压力。
     */
    @Select("select * from usage_record " +
            "where user_id = #{userId} and create_time >= #{from} and create_time < #{to}")
    List<UsageRecord> findInRange(@Param("userId") Long userId,
                                  @Param("from") LocalDateTime from,
                                  @Param("to") LocalDateTime to);
}
