package com.hostel.authz.security;

import com.hostel.authz.repository.JwtBlacklistRepository;
import io.jsonwebtoken.Claims;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.lang.NonNull;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

@Component
public class JwtAuthFilter extends OncePerRequestFilter {

    private static final long TOKEN_CACHE_TTL_MS = 60_000L;
    private final JwtUtil jwtUtil;
    private final JwtBlacklistRepository jwtBlacklistRepository;
    private final Map<String, Long> verifiedNonBlacklistedTokens = new ConcurrentHashMap<>();

    public JwtAuthFilter(JwtUtil jwtUtil, JwtBlacklistRepository jwtBlacklistRepository) {
        this.jwtUtil = jwtUtil;
        this.jwtBlacklistRepository = jwtBlacklistRepository;
    }

    public void evictToken(String token) {
        if (token != null && !token.isBlank()) {
            String raw = token.startsWith("Bearer ") ? token.substring(7) : token;
            verifiedNonBlacklistedTokens.remove(raw);
        }
    }

    private boolean isTokenBlacklistedCached(String jwt) {
        long now = System.currentTimeMillis();
        Long cachedUntil = verifiedNonBlacklistedTokens.get(jwt);
        if (cachedUntil != null && cachedUntil > now) {
            return false;
        }
        boolean blacklisted = jwtBlacklistRepository.existsByToken(jwt);
        if (!blacklisted) {
            if (verifiedNonBlacklistedTokens.size() > 5000) {
                verifiedNonBlacklistedTokens.clear();
            }
            verifiedNonBlacklistedTokens.put(jwt, now + TOKEN_CACHE_TTL_MS);
        } else {
            verifiedNonBlacklistedTokens.remove(jwt);
        }
        return blacklisted;
    }

    @Override
    protected void doFilterInternal(@NonNull HttpServletRequest request,
                                    @NonNull HttpServletResponse response,
                                    @NonNull FilterChain filterChain) throws ServletException, IOException {
        String jwt = getJwtFromRequest(request);

        if (StringUtils.hasText(jwt)) {
            Claims claims = jwtUtil.parseClaimsIfValid(jwt);
            if (claims != null && !isTokenBlacklistedCached(jwt)) {
                String username = claims.getSubject();
                Object userIdClaim = claims.get("userId");
                Long oracleUserId = userIdClaim instanceof Number n ? n.longValue() : null;
                String emailClaim = claims.get("email") != null ? String.valueOf(claims.get("email")) : null;

                @SuppressWarnings("unchecked")
                List<String> roles = claims.get("roles", List.class);
                if (roles == null) {
                    roles = Collections.emptyList();
                }

                List<SimpleGrantedAuthority> authorities = roles.stream()
                        .map(String::toUpperCase)
                        .flatMap(role -> {
                            String roleWithPrefix = role.startsWith("ROLE_") ? role : "ROLE_" + role;
                            String roleWithoutPrefix = role.replace("ROLE_", "");
                            return java.util.stream.Stream.of(roleWithPrefix, roleWithoutPrefix);
                        })
                        .map(SimpleGrantedAuthority::new)
                        .collect(Collectors.toList());

                UsernamePasswordAuthenticationToken authentication = new UsernamePasswordAuthenticationToken(
                        username, null, authorities);
                Object webDetails = new WebAuthenticationDetailsSource().buildDetails(request);
                authentication.setDetails(new AuthenticatedUserDetails(oracleUserId, username, emailClaim, webDetails));

                SecurityContextHolder.getContext().setAuthentication(authentication);
            }
        }

        filterChain.doFilter(request, response);
    }

    private String getJwtFromRequest(HttpServletRequest request) {
        String bearerToken = request.getHeader("Authorization");
        if (StringUtils.hasText(bearerToken) && bearerToken.startsWith("Bearer ")) {
            return bearerToken.substring(7);
        }
        return null;
    }
}
