package dreamcloud.backend.Billing.model;

import java.util.List;

public record UsageTrendVO(
        String range,
        Long total,
        List<UsageTrendPointVO> points
) {
}
