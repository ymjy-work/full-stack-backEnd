package dreamcloud.backend.common.utils;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 从请求中解析客户端真实 IP。
 * 优先读代理透传的头（本地直连场景下这些头通常不存在，直接走 getRemoteAddr）。
 */
public class IpUtils {

    private IpUtils() {}

    public static String getClientIp(HttpServletRequest request) {
        String ip = request.getHeader("X-Forwarded-For");
        if (isValid(ip)) {
            // 多级代理时第一个是最初的客户端地址，后面是经过的各级代理
            return ip.split(",")[0].trim();
        }
        ip = request.getHeader("X-Real-IP");
        if (isValid(ip)) {
            return ip;
        }
        return request.getRemoteAddr();
    }

    private static boolean isValid(String ip) {
        return ip != null && !ip.isBlank() && !"unknown".equalsIgnoreCase(ip);
    }
}
