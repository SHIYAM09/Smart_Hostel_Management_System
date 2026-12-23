package com.hostel.auth.security;

import com.hostel.auth.repository.JwtBlacklistRepository;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.lang.NonNull;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.web.authentication.WebAuthenticationDetailsSource;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class JwtAuthFilter extends OncePerRequestFilter {

    private static final long TOKEN_CACHE_TTL_MS = 60_000L;
    private final JwtUtil jwtUtil;
    private final CustomUserDetailsService customUserDetailsService;
    private final JwtBlacklistRepository jwtBlacklistRepository;
    private final Map<String, Long> verifiedNonBlacklistedTokens = new ConcurrentHashMap<>();

    public JwtAuthFilter(JwtUtil jwtUtil,
                         CustomUserDetailsService customUserDetailsService,
                         JwtBlacklistRepository jwtBlacklistRepository) {
        this.jwtUtil = jwtUtil;
        this.customUserDetailsService = customUserDetailsService;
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

        if (StringUtils.hasText(jwt) && jwtUtil.validateToken(jwt) && !isTokenBlacklistedCached(jwt)) {
            String username = jwtUtil.getUsernameFromToken(jwt);
            UserDetails userDetails = customUserDetailsService.loadUserByUsername(username);

            UsernamePasswordAuthenticationToken authentication = new UsernamePasswordAuthenticationToken(
                    userDetails, null, userDetails.getAuthorities());
            authentication.setDetails(new WebAuthenticationDetailsSource().buildDetails(request));

            SecurityContextHolder.getContext().setAuthentication(authentication);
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
