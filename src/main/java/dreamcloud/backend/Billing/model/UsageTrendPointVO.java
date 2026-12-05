package dreamcloud.backend.Billing.model;

import java.time.LocalDateTime;

public record UsageTrendPointVO(
        LocalDateTime bucketStart,
        Long used
) {
}
