package com.hostel.auth.config;

import com.hostel.auth.entity.Role;
import com.hostel.auth.repository.RoleRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Ensures core security roles (ROLE_ADMIN, ROLE_WARDEN, ROLE_STUDENT) exist in Oracle
 * non-destructively after startup without blocking server readiness.
 */
@Component
public class RoleInitializer implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(RoleInitializer.class);
    private final RoleRepository roleRepository;

    public RoleInitializer(RoleRepository roleRepository) {
        this.roleRepository = roleRepository;
    }

    @Override
    public void run(String... args) {
        CompletableFuture.runAsync(() -> {
            try {
                for (String roleName : List.of("ROLE_ADMIN", "ROLE_WARDEN", "ROLE_STUDENT")) {
                    roleRepository.findByName(roleName).orElseGet(() -> {
                        log.info("Initializing missing Oracle role: {}", roleName);
                        return roleRepository.save(Role.builder()
                                .name(roleName)
                                .description(roleName.replace("ROLE_", "") + " Role")
                                .build());
                    });
                }
            } catch (Exception ex) {
                log.warn("Role initialization deferred (Oracle unreachable at startup): {}", ex.getMessage());
            }
        }, CompletableFuture.delayedExecutor(2, TimeUnit.SECONDS));
    }
}
