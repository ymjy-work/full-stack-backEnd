package dreamcloud.backend.Auth;

import dreamcloud.backend.Auth.model.AuthResponse;
import dreamcloud.backend.Auth.model.LoginRequest;
import dreamcloud.backend.Auth.model.RegisterRequest;
import dreamcloud.backend.common.exception.BusinessException;
import dreamcloud.backend.common.exception.ErrorCode;
import dreamcloud.backend.common.ratelimit.IpRateLimiter;
import dreamcloud.backend.common.result.Result;
import dreamcloud.backend.common.utils.IpUtils;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/auth")
@RequiredArgsConstructor
public class AuthController {

    private final AuthService authService;
    private final IpRateLimiter ipRateLimiter;

    // 登录是撞库/爆破的主要目标，窗口收紧一些；注册刷号的量级通常没这么高，稍微放宽
    private static final long WINDOW_MILLIS = 60_000L;
    private static final int LOGIN_MAX_ATTEMPTS = 10;
    private static final int REGISTER_MAX_ATTEMPTS = 5;

    @PostMapping("/register")
    public Result<AuthResponse> register(@Valid @RequestBody RegisterRequest dto, HttpServletRequest request){
        ipRateLimiter.checkLimit("register:" + IpUtils.getClientIp(request), WINDOW_MILLIS, REGISTER_MAX_ATTEMPTS);
        return Result.success(authService.register(dto));
    }

    @PostMapping ("/login")
    public Result<AuthResponse> login(@Valid @RequestBody LoginRequest dto, HttpServletRequest request){
        ipRateLimiter.checkLimit("login:" + IpUtils.getClientIp(request), WINDOW_MILLIS, LOGIN_MAX_ATTEMPTS);
        return Result.success(authService.login(dto));
    }

    @PostMapping("/logout")
    public Result<Void> logout(@RequestHeader(value = "Authorization", required = false) String authorization){
        if (authorization == null || !authorization.startsWith("Bearer ")) {
            throw new BusinessException(ErrorCode.UNAUTHORIZED);
        }
        authService.logout(authorization.substring(7));
        return Result.success();
    }
}
