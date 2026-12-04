package dreamcloud.backend.User.model;

import jakarta.validation.constraints.NotNull;

public record UpdateAutoRenewDTO(
        @NotNull(message = "autoRenew不能为空")
        Boolean autoRenew
) {
}
