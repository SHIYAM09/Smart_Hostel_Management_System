package com.hostel.auth.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.lang.NonNull;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/**
 * Protects internal service-to-service endpoints (/api/v1/auth/internal/**) using
 * a constant-time verified X-Internal-Service-Key header or authenticated ADMIN/WARDEN JWT.
 */
@Component
public class InternalServiceAuthFilter extends OncePerRequestFilter {

    public static final String INTERNAL_HEADER = "X-Internal-Service-Key";

    @Value("${app.internal.service-key:}")
    private String internalServiceKey;

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request,
                                    @NonNull HttpServletResponse response,
                                    @NonNull FilterChain filterChain) throws ServletException, IOException {
        String path = request.getRequestURI();
        if (path != null && path.startsWith("/api/v1/auth/internal")) {
            String suppliedKey = request.getHeader(INTERNAL_HEADER);
            boolean validKey = internalServiceKey != null && !internalServiceKey.isBlank()
                    && suppliedKey != null
                    && MessageDigest.isEqual(
                            internalServiceKey.getBytes(StandardCharsets.UTF_8),
                            suppliedKey.getBytes(StandardCharsets.UTF_8));

            Authentication auth = SecurityContextHolder.getContext().getAuthentication();
            boolean isAdminOrWarden = auth != null && auth.isAuthenticated() && auth.getAuthorities().stream()
                    .anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()) || "ROLE_WARDEN".equals(a.getAuthority()));

            if (!validKey && !isAdminOrWarden) {
                response.setStatus(HttpServletResponse.SC_FORBIDDEN);
                response.setContentType("application/json");
                response.getWriter().write("{\"success\":false,\"message\":\"Forbidden: valid internal service credential required\"}");
                return;
            }
        }
        filterChain.doFilter(request, response);
    }
}
