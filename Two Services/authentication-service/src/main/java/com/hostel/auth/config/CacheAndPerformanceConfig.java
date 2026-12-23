package com.hostel.auth.config;

import com.github.benmanes.caffeine.cache.Caffeine;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.cache.caffeine.CaffeineCache;
import org.springframework.cache.support.SimpleCacheManager;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.lang.NonNull;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

@Configuration
@EnableCaching
@EnableAsync
public class CacheAndPerformanceConfig {

    private static final Logger log = LoggerFactory.getLogger(CacheAndPerformanceConfig.class);

    @Bean
    public CacheManager cacheManager() {
        SimpleCacheManager manager = new SimpleCacheManager();
        manager.setCaches(List.of(
                buildCache("userDetails", 30, TimeUnit.SECONDS, 2000),
                buildCache("jwtBlacklist", 60, TimeUnit.SECONDS, 5000),
                buildCache("roles", 5, TimeUnit.MINUTES, 50)
        ));
        manager.initializeCaches();
        return manager;
    }

    private CaffeineCache buildCache(String name, long duration, TimeUnit unit, long maxSize) {
        return new CaffeineCache(name, Caffeine.newBuilder()
                .expireAfterWrite(duration, unit)
                .maximumSize(maxSize)
                .recordStats()
                .build());
    }

    @Bean(name = "taskExecutor")
    public Executor taskExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(8);
        executor.setQueueCapacity(200);
        executor.setThreadNamePrefix("auth-async-");
        executor.initialize();
        return executor;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void logStartupTime() {
        long uptimeMs = ManagementFactory.getRuntimeMXBean().getUptime();
        log.info("PERF_STARTUP service=authentication-service readyInMs={}", uptimeMs);
    }

    @Component
    @Order(Ordered.HIGHEST_PRECEDENCE)
    public static class RequestTimingFilter extends OncePerRequestFilter {

        private static final long SLOW_THRESHOLD_MS = 500L;
        private final MeterRegistry meterRegistry;

        public RequestTimingFilter(@Autowired(required = false) MeterRegistry meterRegistry) {
            this.meterRegistry = meterRegistry;
        }

        @Override
        protected void doFilterInternal(@NonNull HttpServletRequest request,
                                        @NonNull HttpServletResponse response,
                                        @NonNull FilterChain filterChain) throws ServletException, IOException {
            long startNs = System.nanoTime();
            try {
                filterChain.doFilter(request, response);
            } finally {
                long durationMs = (System.nanoTime() - startNs) / 1_000_000L;
                if (!response.isCommitted()) {
                    response.setHeader("X-Response-Time-Ms", String.valueOf(durationMs));
                }
                String path = request.getRequestURI();
                if (meterRegistry != null && path != null && !path.startsWith("/actuator")) {
                    meterRegistry.timer("hostel.auth.latency", "method", request.getMethod(), "uri", path)
                            .record(durationMs, TimeUnit.MILLISECONDS);
                }
                if (durationMs > SLOW_THRESHOLD_MS && path != null && !path.startsWith("/actuator")) {
                    log.warn("PERF_SLOW_ENDPOINT method={} path={} status={} durationMs={}",
                            request.getMethod(), path, response.getStatus(), durationMs);
                }
            }
        }
    }
}
