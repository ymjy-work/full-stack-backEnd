package dreamcloud.backend.Billing.model;

import jakarta.validation.constraints.NotBlank;

public record ConsumeDTO(
        @NotBlank(message = "action不能为空")
        String action
) {
}
