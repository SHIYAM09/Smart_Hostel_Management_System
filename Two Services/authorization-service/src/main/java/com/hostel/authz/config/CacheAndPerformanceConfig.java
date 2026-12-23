package com.hostel.authz.config;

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
import org.springframework.core.MethodParameter;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.lang.NonNull;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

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
                buildCache("staffDashboard", 20, TimeUnit.SECONDS, 50),
                buildCache("studentDashboard", 20, TimeUnit.SECONDS, 2000),
                buildCache("students", 30, TimeUnit.SECONDS, 100),
                buildCache("wardens", 30, TimeUnit.SECONDS, 100),
                buildCache("rooms", 30, TimeUnit.SECONDS, 100),
                buildCache("messMenus", 60, TimeUnit.SECONDS, 50),
                buildCache("hostelBlocks", 60, TimeUnit.SECONDS, 50),
                buildCache("notifications", 20, TimeUnit.SECONDS, 100)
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
        executor.setCorePoolSize(4);
        executor.setMaxPoolSize(12);
        executor.setQueueCapacity(200);
        executor.setThreadNamePrefix("authz-async-");
        executor.initialize();
        return executor;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void logStartupTime() {
        long uptimeMs = ManagementFactory.getRuntimeMXBean().getUptime();
        log.info("PERF_STARTUP service=authorization-service readyInMs={}", uptimeMs);
    }

    @RestControllerAdvice
    public static class ResponseTimingAdvice implements ResponseBodyAdvice<Object> {
        @Override
        public boolean supports(@NonNull MethodParameter returnType, @NonNull Class<? extends HttpMessageConverter<?>> converterType) {
            return true;
        }

        @Override
        public Object beforeBodyWrite(Object body, @NonNull MethodParameter returnType, @NonNull MediaType selectedContentType,
                                      @NonNull Class<? extends HttpMessageConverter<?>> selectedConverterType,
                                      @NonNull ServerHttpRequest request, @NonNull ServerHttpResponse response) {
            var attrs = RequestContextHolder.getRequestAttributes();
            if (attrs instanceof ServletRequestAttributes servletAttrs) {
                Object startObj = servletAttrs.getRequest().getAttribute(RequestTimingFilter.START_TIME_ATTR);
                if (startObj instanceof Long startNs) {
                    long durationMs = (System.nanoTime() - startNs) / 1_000_000L;
                    response.getHeaders().set("X-Response-Time-Ms", String.valueOf(durationMs));
                }
            }
            return body;
        }
    }

    @Component
    @Order(Ordered.HIGHEST_PRECEDENCE)
    public static class RequestTimingFilter extends OncePerRequestFilter {

        public static final String START_TIME_ATTR = "hostel.request.startNs";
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
            request.setAttribute(START_TIME_ATTR, startNs);
            try {
                filterChain.doFilter(request, response);
            } finally {
                long durationMs = (System.nanoTime() - startNs) / 1_000_000L;
                if (!response.isCommitted() && response.getHeader("X-Response-Time-Ms") == null) {
                    response.setHeader("X-Response-Time-Ms", String.valueOf(durationMs));
                }
                String path = request.getRequestURI();
                if (meterRegistry != null && path != null && !path.startsWith("/actuator")) {
                    meterRegistry.timer("hostel.api.latency", "method", request.getMethod(), "uri", normalizeUri(path))
                            .record(durationMs, TimeUnit.MILLISECONDS);
                }
                if (durationMs > SLOW_THRESHOLD_MS && path != null && !path.startsWith("/actuator")) {
                    log.warn("PERF_SLOW_ENDPOINT method={} path={} status={} durationMs={}",
                            request.getMethod(), path, response.getStatus(), durationMs);
                }
            }
        }

        private String normalizeUri(String path) {
            return path.replaceAll("/[0-9a-fA-F]{24}", "/{id}")
                    .replaceAll("/\\d+", "/{id}");
        }
    }
}
