package dreamcloud.backend.Billing;

import dreamcloud.backend.Billing.model.ConsumeDTO;
import dreamcloud.backend.Billing.model.QuotaVO;
import dreamcloud.backend.Billing.model.SubscribeDTO;
import dreamcloud.backend.Billing.model.UsageTrendVO;
import dreamcloud.backend.common.context.UserContext;
import dreamcloud.backend.common.result.Result;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/billing")
@RequiredArgsConstructor
public class BillingController {
    private final BillingService billingService;

    @PostMapping("/subscribe")
    public Result<QuotaVO> subscribe(@Valid @RequestBody SubscribeDTO dto){
        return Result.success( billingService.upgradePlan(dto));
    }

    @PostMapping("/consume")
    public Result<QuotaVO> consume(@Valid @RequestBody ConsumeDTO dto){
       return Result.success(billingService.consume(dto));
    }

    @GetMapping("/quota")
    public Result<QuotaVO> quota(){
        return Result.success(billingService.quota(UserContext.getUserId()));
    }

    @GetMapping("/usage-trend")
    public Result<UsageTrendVO> usageTrend(@RequestParam String range){
        return Result.success(billingService.usageTrend(range));
    }


}