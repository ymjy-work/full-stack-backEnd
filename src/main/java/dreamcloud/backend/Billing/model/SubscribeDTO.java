package dreamcloud.backend.Billing.model;

import jakarta.validation.constraints.NotNull;

public record SubscribeDTO(
        @NotNull(message = "套餐ID不能为空")
        Long planId
) {
}
