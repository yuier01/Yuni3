package com.yuier.yuni.webapi.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Set;

/**
 * 整个管理面的统一访问控制（保留原类名以兼容既有装配）。
 *
 * <p>配置了 {@code yuni.adapter.admin-token} 时，请求必须通过
 * {@code X-Admin-Token} 或 Bearer 头提供该令牌。未配置令牌时只允许本机回环地址，
 * 防止管理接口在局域网中默认裸奔。该过滤器覆盖 /admin/** 的所有管理接口，
 * 不再只为适配器 API 单独设防。</p>
 */
@Component
public class AdapterAdminAuthFilter extends OncePerRequestFilter {

    private static final Set<String> LOOPBACK_ADDRESSES = Set.of("127.0.0.1", "0:0:0:0:0:0:0:1", "::1");

    private final String configuredToken;

    public AdapterAdminAuthFilter(@Value("${yuni.admin.token:${yuni.adapter.admin-token:}}") String configuredToken) {
        this.configuredToken = configuredToken == null ? "" : configuredToken.trim();
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return !("/admin".equals(path) || path.startsWith("/admin/"))
                || "OPTIONS".equalsIgnoreCase(request.getMethod());
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        if (!configuredToken.isEmpty()) {
            String supplied = suppliedToken(request);
            if (supplied == null || !MessageDigest.isEqual(
                    configuredToken.getBytes(StandardCharsets.UTF_8),
                    supplied.getBytes(StandardCharsets.UTF_8))) {
                reject(response, 401, "管理接口令牌缺失或无效");
                return;
            }
        } else if (!LOOPBACK_ADDRESSES.contains(request.getRemoteAddr())) {
            reject(response, 403, "未配置管理令牌，仅允许本机访问");
            return;
        }
        filterChain.doFilter(request, response);
    }

    private static String suppliedToken(HttpServletRequest request) {
        String explicit = request.getHeader("X-Admin-Token");
        if (explicit != null && !explicit.isBlank()) {
            return explicit.trim();
        }
        String authorization = request.getHeader("Authorization");
        if (authorization != null && authorization.regionMatches(true, 0, "Bearer ", 0, 7)) {
            String value = authorization.substring(7).trim();
            return value.isEmpty() ? null : value;
        }
        return null;
    }

    private static void reject(HttpServletResponse response, int status, String message) throws IOException {
        response.setStatus(status);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write("{\"code\":" + status + ",\"data\":null,\"message\":\"" + message + "\"}");
    }
}
