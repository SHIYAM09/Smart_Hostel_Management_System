package com.hostel.auth.service;

import com.hostel.auth.client.HostelServiceClient;
import com.hostel.auth.entity.JwtBlacklist;
import com.hostel.auth.entity.LoginHistory;
import com.hostel.auth.entity.RefreshToken;
import com.hostel.auth.entity.UserSession;
import com.hostel.auth.dto.*;
import com.hostel.auth.entity.Role;
import com.hostel.auth.entity.User;
import com.hostel.auth.security.BadRequestException;
import com.hostel.auth.security.DuplicateResourceException;
import com.hostel.auth.security.ResourceNotFoundException;
import com.hostel.auth.security.UnauthorizedException;
import com.hostel.auth.repository.*;
import com.hostel.auth.security.JwtAuthFilter;
import com.hostel.auth.security.JwtUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.cache.CacheManager;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.Executor;
import java.util.stream.Collectors;

@Service
public class AuthServiceImpl implements AuthService {

    private static final Logger log = LoggerFactory.getLogger(AuthServiceImpl.class);

    private final UserRepository userRepository;
    private final RoleRepository roleRepository;
    private final UserSessionRepository userSessionRepository;
    private final RefreshTokenRepository refreshTokenRepository;
    private final LoginHistoryRepository loginHistoryRepository;
    private final JwtBlacklistRepository jwtBlacklistRepository;
    private final PasswordEncoder passwordEncoder;
    private final AuthenticationManager authenticationManager;
    private final JwtUtil jwtUtil;

    @Autowired(required = false)
    @Qualifier("taskExecutor")
    private Executor taskExecutor;

    @Autowired(required = false)
    private CacheManager cacheManager;

    @Autowired(required = false)
    private JwtAuthFilter jwtAuthFilter;

    @Autowired(required = false)
    private HostelServiceClient hostelServiceClient;

    private static final String EMAIL_REGEX = "^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$";

    public AuthServiceImpl(UserRepository userRepository,
                           RoleRepository roleRepository,
                           UserSessionRepository userSessionRepository,
                           RefreshTokenRepository refreshTokenRepository,
                           LoginHistoryRepository loginHistoryRepository,
                           JwtBlacklistRepository jwtBlacklistRepository,
                           PasswordEncoder passwordEncoder,
                           AuthenticationManager authenticationManager,
                           JwtUtil jwtUtil) {
        this.userRepository = userRepository;
        this.roleRepository = roleRepository;
        this.userSessionRepository = userSessionRepository;
        this.refreshTokenRepository = refreshTokenRepository;
        this.loginHistoryRepository = loginHistoryRepository;
        this.jwtBlacklistRepository = jwtBlacklistRepository;
        this.passwordEncoder = passwordEncoder;
        this.authenticationManager = authenticationManager;
        this.jwtUtil = jwtUtil;
    }

    @Override
    @Transactional
    public AuthResponse register(RegisterRequest request) {
        String normalizedUsername = request.getUsername() != null ? request.getUsername().trim() : "";
        String normalizedEmail = request.getEmail() != null ? request.getEmail().trim().toLowerCase(Locale.ROOT) : "";

        if (normalizedUsername.isEmpty()) {
            throw new BadRequestException("Username is required.");
        }
        if (normalizedEmail.isEmpty()) {
            throw new BadRequestException("Email is required.");
        }

        if (Boolean.TRUE.equals(userRepository.existsByUsername(normalizedUsername))
                || Boolean.TRUE.equals(userRepository.existsByUsernameIgnoreCase(normalizedUsername))) {
            throw new DuplicateResourceException("Username already exists.");
        }

        Optional<User> existingEmailUser = userRepository.findByEmailIgnoreCase(normalizedEmail);
        if (existingEmailUser.isPresent()) {
            if ("WARDEN".equalsIgnoreCase(existingEmailUser.get().getCreatedBy())) {
                throw new DuplicateResourceException("Your account has already been created by your warden. Please log in.");
            }
            throw new DuplicateResourceException("This email is already registered. Please log in using your existing account.");
        }
        if (Boolean.TRUE.equals(userRepository.existsByEmail(normalizedEmail))) {
            throw new DuplicateResourceException("This email is already registered. Please log in using your existing account.");
        }

        Role studentRole = roleRepository.findByName("ROLE_STUDENT")
                .orElseGet(() -> roleRepository.save(Role.builder().name("ROLE_STUDENT").description("Student Role").build()));
        Set<Role> roles = Collections.singleton(studentRole);

        String name = request.getFullName() != null && !request.getFullName().isBlank() ? request.getFullName().trim() : normalizedUsername;
        boolean bridgeActive = hostelServiceClient != null && hostelServiceClient.isConfigured();

        User user = User.builder()
                .username(normalizedUsername)
                .email(normalizedEmail)
                .password(passwordEncoder.encode(request.getPassword()))
                .fullName(name)
                .phone(request.getPhone() != null ? request.getPhone().trim() : null)
                .active(true)
                .createdBy("SELF")
                .profileStatus(bridgeActive ? "PENDING_PROFILE" : "ACTIVE")
                .roles(roles)
                .build();

        User savedUser = userRepository.save(user);
        if (savedUser == null) savedUser = user;

        Map<String, Object> mongoProfile = null;
        if (bridgeActive) {
            try {
                mongoProfile = hostelServiceClient.createStudentProfileFromAuth(savedUser.getId(), request, normalizedEmail);
                savedUser.setProfileStatus("ACTIVE");
                savedUser = userRepository.save(savedUser);
            } catch (Exception ex) {
                log.error("Cross-DB error during /register for oracleUserId={}: MongoDB student creation failed ({}). Retaining PENDING_PROFILE for safe retry.",
                        savedUser.getId(), ex.getMessage());
            }
        }

        Authentication authentication = authenticationManager.authenticate(
                new UsernamePasswordAuthenticationToken(normalizedUsername, request.getPassword())
        );

        List<String> roleNames = savedUser.getRoles().stream().map(Role::getName).collect(Collectors.toList());
        String accessToken = jwtUtil.generateAccessToken(savedUser.getId(), savedUser.getUsername(), savedUser.getEmail(), roleNames);
        if (accessToken == null) {
            accessToken = jwtUtil.generateAccessToken(authentication);
        }
        String refreshTokenStr = jwtUtil.generateRefreshToken(savedUser.getUsername());

        refreshTokenRepository.save(RefreshToken.builder()
                .username(savedUser.getUsername())
                .token(refreshTokenStr)
                .expiryDate(Instant.now().plusMillis(604800000))
                .revoked(false)
                .build());

        log.info("User registered successfully in Oracle: username={}, userId={}", savedUser.getUsername(), savedUser.getId());

        AuthResponse.AuthResponseBuilder respBuilder = AuthResponse.builder()
                .accessToken(accessToken)
                .refreshToken(refreshTokenStr)
                .tokenType("Bearer")
                .userId(savedUser.getId())
                .oracleUserId(savedUser.getId())
                .username(savedUser.getUsername())
                .email(savedUser.getEmail())
                .fullName(savedUser.getFullName())
                .phone(savedUser.getPhone())
                .role("student")
                .roles(new HashSet<>(roleNames))
                .createdBy(savedUser.getCreatedBy())
                .profileStatus(savedUser.getProfileStatus());

        if (mongoProfile != null) {
            applyStudentProfileToAuthResponse(respBuilder, mongoProfile);
        }
        return respBuilder.build();
    }

    @Override
    public AuthResponse login(LoginRequest request, String ipAddress, String userAgent) {
        long startNs = System.nanoTime();
        try {
            String identifier = request.getUsernameOrEmail() != null ? request.getUsernameOrEmail().trim() : "";
            Authentication authentication = authenticationManager.authenticate(
                    new UsernamePasswordAuthenticationToken(identifier, request.getPassword())
            );

            User user = userRepository.findByUsername(identifier)
                    .or(() -> userRepository.findByEmail(identifier.toLowerCase(Locale.ROOT)))
                    .or(() -> userRepository.findFirstByUsernameIgnoreCaseOrEmailIgnoreCase(identifier, identifier))
                    .orElseThrow(() -> new ResourceNotFoundException("User not found"));

            List<String> roleNames = user.getRoles().stream().map(Role::getName).collect(Collectors.toList());
            String accessToken = jwtUtil.generateAccessToken(user.getId(), user.getUsername(), user.getEmail(), roleNames);
            if (accessToken == null) {
                accessToken = jwtUtil.generateAccessToken(authentication);
            }
            String refreshTokenStr = jwtUtil.generateRefreshToken(user.getUsername());

            refreshTokenRepository.save(RefreshToken.builder()
                    .username(user.getUsername())
                    .token(refreshTokenStr)
                    .expiryDate(Instant.now().plusMillis(604800000))
                    .revoked(false)
                    .build());

            String primaryRole = roleNames.isEmpty() ? "student" : roleNames.get(0).replace("ROLE_", "").toLowerCase(Locale.ROOT);
            AuthResponse.AuthResponseBuilder respBuilder = AuthResponse.builder()
                    .accessToken(accessToken)
                    .refreshToken(refreshTokenStr)
                    .tokenType("Bearer")
                    .userId(user.getId())
                    .oracleUserId(user.getId())
                    .username(user.getUsername())
                    .email(user.getEmail())
                    .fullName(user.getFullName())
                    .phone(user.getPhone())
                    .role(primaryRole)
                    .roles(new HashSet<>(roleNames))
                    .createdBy(user.getCreatedBy())
                    .profileStatus(user.getProfileStatus());

            if ("student".equalsIgnoreCase(primaryRole) && hostelServiceClient != null && hostelServiceClient.isConfigured()) {
                Map<String, Object> mongoProfile = hostelServiceClient.getStudentProfileByOracleUserId(user.getId());
                if (mongoProfile != null) {
                    applyStudentProfileToAuthResponse(respBuilder, mongoProfile);
                    respBuilder.profileMissing(false);
                } else {
                    log.error("Data consistency issue (Scenario E): Oracle student userId={} (username={}) has no linked MongoDB student profile.",
                            user.getId(), user.getUsername());
                    respBuilder.profileMissing(true);
                    respBuilder.studentProfileError("Student profile not found for your account. Please contact your warden or administrator.");
                }
            }

            final String resolvedUsername = user.getUsername();
            final String resolvedToken = accessToken;
            Runnable auditTask = () -> {
                try {
                    userSessionRepository.save(UserSession.builder()
                            .username(resolvedUsername)
                            .token(resolvedToken)
                            .ipAddress(ipAddress)
                            .userAgent(userAgent)
                            .loginTime(LocalDateTime.now())
                            .lastAccessedTime(LocalDateTime.now())
                            .active(true)
                            .build());
                    loginHistoryRepository.save(LoginHistory.builder()
                            .username(resolvedUsername)
                            .status("SUCCESS")
                            .ipAddress(ipAddress)
                            .userAgent(userAgent)
                            .timestamp(LocalDateTime.now())
                            .build());
                } catch (Exception asyncEx) {
                    log.warn("Async login audit logging failed for {}: {}", resolvedUsername, asyncEx.getMessage());
                }
            };
            if (taskExecutor != null) {
                taskExecutor.execute(auditTask);
            } else {
                auditTask.run();
            }

            long durationMs = (System.nanoTime() - startNs) / 1_000_000L;
            log.info("PERF_LOGIN service=authentication-service user={} oracleUserId={} durationMs={}", user.getUsername(), user.getId(), durationMs);

            return respBuilder.build();
        } catch (Exception e) {
            Runnable failTask = () -> {
                try {
                    loginHistoryRepository.save(LoginHistory.builder()
                            .username(request.getUsernameOrEmail())
                            .status("FAILED")
                            .ipAddress(ipAddress)
                            .userAgent(userAgent)
                            .failureReason(e.getMessage())
                            .timestamp(LocalDateTime.now())
                            .build());
                } catch (Exception asyncEx) {
                    log.warn("Async failed-login audit logging failed: {}", asyncEx.getMessage());
                }
            };
            if (taskExecutor != null) {
                taskExecutor.execute(failTask);
            } else {
                failTask.run();
            }
            throw new UnauthorizedException("Invalid username or password!");
        }
    }

    @Override
    @Transactional
    public ApiResponse<String> logout(String token, String username) {
        if (token != null && token.startsWith("Bearer ")) {
            token = token.substring(7);
        }

        if (token != null) {
            if (jwtAuthFilter != null) {
                jwtAuthFilter.evictToken(token);
            }
            jwtBlacklistRepository.save(JwtBlacklist.builder()
                    .token(token)
                    .username(username)
                    .reason("User logged out")
                    .blacklistedAt(LocalDateTime.now())
                    .build());
        }

        if (username != null) {
            if (cacheManager != null && cacheManager.getCache("userDetails") != null) {
                cacheManager.getCache("userDetails").evict(username.trim().toLowerCase(Locale.ROOT));
            }
            userSessionRepository.findByUsernameAndActiveTrue(username)
                    .forEach(session -> {
                        session.setActive(false);
                        userSessionRepository.save(session);
                    });
            refreshTokenRepository.deleteByUsername(username);
        }

        log.info("User logged out: {}", username);
        return ApiResponse.success("User logged out successfully.");
    }

    @Override
    public TokenRefreshResponse refreshToken(RefreshTokenRequest request) {
        RefreshToken storedToken = refreshTokenRepository.findByToken(request.getRefreshToken())
                .orElseThrow(() -> new UnauthorizedException("Invalid refresh token"));

        if (storedToken.isRevoked() || storedToken.getExpiryDate().isBefore(Instant.now())) {
            throw new UnauthorizedException("Refresh token was expired or revoked");
        }

        if (!jwtUtil.validateToken(request.getRefreshToken())) {
            throw new UnauthorizedException("Invalid or expired refresh token!");
        }

        String username = jwtUtil.getUsernameFromToken(request.getRefreshToken());
        User user = userRepository.findByUsername(username)
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + username));

        Authentication authentication = new UsernamePasswordAuthenticationToken(
                user.getUsername(), null,
                user.getRoles().stream()
                        .map(r -> new org.springframework.security.core.authority.SimpleGrantedAuthority(r.getName()))
                        .collect(Collectors.toList())
        );

        String newAccessToken = jwtUtil.generateAccessToken(authentication);
        String newRefreshToken = jwtUtil.generateRefreshToken(user.getUsername());

        storedToken.setRevoked(true);
        refreshTokenRepository.save(storedToken);

        refreshTokenRepository.save(RefreshToken.builder()
                .username(user.getUsername())
                .token(newRefreshToken)
                .expiryDate(Instant.now().plusMillis(604800000))
                .revoked(false)
                .build());

        return TokenRefreshResponse.builder()
                .accessToken(newAccessToken)
                .refreshToken(newRefreshToken)
                .build();
    }

    @Override
    public ApiResponse<String> changePassword(String username, ChangePasswordRequest request) {
        User user = userRepository.findByUsername(username)
                .orElseThrow(() -> new ResourceNotFoundException("User not found: " + username));

        if (!passwordEncoder.matches(request.getOldPassword(), user.getPassword())) {
            throw new BadRequestException("Incorrect old password!");
        }

        user.setPassword(passwordEncoder.encode(request.getNewPassword()));
        userRepository.save(user);

        log.info("Password changed for user: {}", username);
        return ApiResponse.success("Password changed successfully.");
    }

    @Override
    public ApiResponse<String> forgotPassword(ForgotPasswordRequest request) {
        User user = userRepository.findByEmail(request.getEmail())
                .orElseThrow(() -> new ResourceNotFoundException("User not found with email: " + request.getEmail()));

        String resetToken = String.format("%06d", new Random().nextInt(900000) + 100000);
        user.setResetToken(resetToken);
        user.setResetTokenExpiry(LocalDateTime.now().plusMinutes(15));
        userRepository.save(user);

        log.info("OTP generated for forgot password: {}", resetToken);
        return ApiResponse.success("Password reset OTP generated: " + resetToken, resetToken);
    }

    @Override
    public ApiResponse<String> resetPassword(ResetPasswordRequest request) {
        User user = userRepository.findByResetToken(request.getToken())
                .orElseThrow(() -> new BadRequestException("Invalid reset token!"));

        if (user.getResetTokenExpiry() == null || user.getResetTokenExpiry().isBefore(LocalDateTime.now())) {
            throw new BadRequestException("Reset token has expired!");
        }

        user.setPassword(passwordEncoder.encode(request.getNewPassword()));
        user.setResetToken(null);
        user.setResetTokenExpiry(null);
        userRepository.save(user);

        log.info("Password reset successfully for user: {}", user.getUsername());
        return ApiResponse.success("Password reset successfully.");
    }

    @Override
    public ApiResponse<String> verifyOtp(OtpVerifyRequest request) {
        User user = userRepository.findByEmail(request.getEmail())
                .orElseThrow(() -> new ResourceNotFoundException("User not found with email: " + request.getEmail()));

        if (user.getResetToken() == null || !user.getResetToken().equals(request.getOtpCode())) {
            throw new BadRequestException("Invalid OTP code");
        }

        if (user.getResetTokenExpiry() == null || user.getResetTokenExpiry().isBefore(LocalDateTime.now())) {
            throw new BadRequestException("OTP code has expired");
        }

        return ApiResponse.success("OTP verified successfully.");
    }

    @Override
    public AuthMeDto getMe(String username) {
        User user = userRepository.findByUsername(username)
                .orElseThrow(() -> new ResourceNotFoundException("User not found with username: " + username));

        return AuthMeDto.builder()
                .id(user.getId())
                .username(user.getUsername())
                .email(user.getEmail())
                .fullName(user.getFullName())
                .phone(user.getPhone())
                .active(user.isActive())
                .createdBy(user.getCreatedBy())
                .profileStatus(user.getProfileStatus())
                .roles(user.getRoles().stream().map(Role::getName).collect(Collectors.toSet()))
                .build();
    }

    @Override
    public List<LoginHistory> getLoginHistory(String username) {
        return loginHistoryRepository.findByUsernameOrderByTimestampDesc(username);
    }

    @Override
    public List<UserSession> getUserSessions(String username) {
        return userSessionRepository.findByUsernameAndActiveTrue(username);
    }

    @Override
    @Transactional
    public InternalUserResponse provisionStudentUser(InternalStudentProvisionRequest request) {
        String normalizedEmail = request.getEmail() != null ? request.getEmail().trim().toLowerCase(Locale.ROOT) : "";
        if (normalizedEmail.isEmpty() || !normalizedEmail.matches(EMAIL_REGEX)) {
            throw new BadRequestException("A valid student email is required.");
        }

        Optional<User> existingOpt = userRepository.findByEmailIgnoreCase(normalizedEmail);
        if (existingOpt.isPresent()) {
            User existing = existingOpt.get();
            if ("PENDING_PROFILE".equalsIgnoreCase(existing.getProfileStatus()) && "WARDEN".equalsIgnoreCase(existing.getCreatedBy())) {
                log.info("Idempotent retry for warden-created Oracle account: email={}, oracleUserId={}", normalizedEmail, existing.getId());
                return toInternalUserResponse(existing);
            }
            throw new DuplicateResourceException("A user with this email is already registered.");
        }

        String rawPass = request.getPassword() != null ? request.getPassword() : "";
        if (rawPass.length() < 6) {
            throw new BadRequestException("Password must be at least 6 characters.");
        }

        String requestedUsername = request.getUsername() != null ? request.getUsername().trim() : "";
        String candidateUsername = requestedUsername.isBlank() ? normalizedEmail : requestedUsername;
        if (Boolean.TRUE.equals(userRepository.existsByUsernameIgnoreCase(candidateUsername))) {
            if (!requestedUsername.isBlank()) {
                throw new DuplicateResourceException("Username already exists.");
            }
            candidateUsername = normalizedEmail.split("@")[0] + "_" + (System.currentTimeMillis() % 100000);
        }

        Role studentRole = roleRepository.findByName("ROLE_STUDENT")
                .orElseGet(() -> roleRepository.save(Role.builder().name("ROLE_STUDENT").description("Student Role").build()));

        User user = User.builder()
                .username(candidateUsername)
                .email(normalizedEmail)
                .password(passwordEncoder.encode(rawPass))
                .fullName(request.getFullName() != null && !request.getFullName().isBlank() ? request.getFullName().trim() : candidateUsername)
                .phone(request.getPhone() != null ? request.getPhone().trim() : null)
                .active(true)
                .createdBy(request.getCreatedBy() != null && !request.getCreatedBy().isBlank() ? request.getCreatedBy().trim().toUpperCase(Locale.ROOT) : "WARDEN")
                .profileStatus("PENDING_PROFILE")
                .roles(Collections.singleton(studentRole))
                .build();

        User saved = userRepository.save(user);
        if (saved == null) saved = user;
        log.info("Provisioned Oracle student user: oracleUserId={}, email={}, profileStatus=PENDING_PROFILE", saved.getId(), saved.getEmail());
        return toInternalUserResponse(saved);
    }

    @Override
    @Transactional
    public InternalUserResponse updateProfileStatus(Long userId, String status) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("Oracle user not found: " + userId));
        String normalized = (status != null && !status.isBlank()) ? status.trim().toUpperCase(Locale.ROOT) : "ACTIVE";
        user.setProfileStatus(normalized);
        if ("ACTIVE".equals(normalized)) {
            user.setActive(true);
        }
        User saved = userRepository.save(user);
        if (saved == null) saved = user;
        if (cacheManager != null && cacheManager.getCache("userDetails") != null && saved.getUsername() != null) {
            cacheManager.getCache("userDetails").evict(saved.getUsername().trim().toLowerCase(Locale.ROOT));
        }
        return toInternalUserResponse(saved);
    }

    @Override
    @Transactional
    public InternalUserResponse updateBasicUserInfo(Long userId, Map<String, String> updates) {
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("Oracle user not found: " + userId));
        if (updates != null) {
            String fullName = updates.get("fullName");
            if (fullName != null && !fullName.isBlank()) {
                user.setFullName(fullName.trim());
            }
            String phone = updates.get("phone");
            if (phone != null) {
                user.setPhone(phone.trim());
            }
            String email = updates.get("email");
            if (email != null && !email.isBlank()) {
                String normEmail = email.trim().toLowerCase(Locale.ROOT);
                if (!normEmail.matches(EMAIL_REGEX)) {
                    throw new BadRequestException("Please enter a valid email address.");
                }
                if (!normEmail.equalsIgnoreCase(user.getEmail())) {
                    userRepository.findByEmailIgnoreCase(normEmail).ifPresent(other -> {
                        if (!Objects.equals(other.getId(), user.getId())) {
                            throw new DuplicateResourceException("A user with this email is already registered.");
                        }
                    });
                    user.setEmail(normEmail);
                }
            }
        }
        User saved = userRepository.save(user);
        if (saved == null) saved = user;
        if (cacheManager != null && cacheManager.getCache("userDetails") != null) {
            if (saved.getUsername() != null) cacheManager.getCache("userDetails").evict(saved.getUsername().trim().toLowerCase(Locale.ROOT));
            if (saved.getEmail() != null) cacheManager.getCache("userDetails").evict(saved.getEmail().trim().toLowerCase(Locale.ROOT));
        }
        return toInternalUserResponse(saved);
    }

    @Override
    public InternalUserResponse lookupUserByIdentifier(String identifier) {
        if (identifier == null || identifier.isBlank()) return null;
        String safe = identifier.trim();
        return userRepository.findFirstByUsernameIgnoreCaseOrEmailIgnoreCase(safe, safe)
                .map(this::toInternalUserResponse)
                .orElse(null);
    }

    @Override
    @Transactional
    public InternalUserResponse migrateLegacyUser(InternalStudentProvisionRequest request) {
        String normalizedEmail = request.getEmail() != null ? request.getEmail().trim().toLowerCase(Locale.ROOT) : "";
        if (normalizedEmail.isEmpty()) {
            throw new BadRequestException("Email is required for legacy user migration.");
        }
        Optional<User> existing = userRepository.findByEmailIgnoreCase(normalizedEmail);
        if (existing.isPresent()) {
            // Never overwrite existing Oracle users or passwords
            return toInternalUserResponse(existing.get());
        }
        String username = request.getUsername() != null && !request.getUsername().isBlank() ? request.getUsername().trim() : normalizedEmail;
        if (Boolean.TRUE.equals(userRepository.existsByUsernameIgnoreCase(username))) {
            username = normalizedEmail;
        }
        Role studentRole = roleRepository.findByName("ROLE_STUDENT")
                .orElseGet(() -> roleRepository.save(Role.builder().name("ROLE_STUDENT").description("Student Role").build()));

        String encodedPassword = (request.getPasswordHash() != null && request.getPasswordHash().startsWith("$2"))
                ? request.getPasswordHash()
                : passwordEncoder.encode(request.getPassword() != null && !request.getPassword().isBlank() ? request.getPassword() : UUID.randomUUID().toString());

        User user = User.builder()
                .username(username)
                .email(normalizedEmail)
                .password(encodedPassword)
                .fullName(request.getFullName() != null && !request.getFullName().isBlank() ? request.getFullName().trim() : username)
                .phone(request.getPhone() != null ? request.getPhone().trim() : null)
                .active(true)
                .createdBy(request.getCreatedBy() != null ? request.getCreatedBy() : "MIGRATION")
                .profileStatus("ACTIVE")
                .roles(Collections.singleton(studentRole))
                .build();

        User saved = userRepository.save(user);
        if (saved == null) saved = user;
        log.info("Migrated legacy student user non-destructively to Oracle: oracleUserId={}, email={}", saved.getId(), saved.getEmail());
        return toInternalUserResponse(saved);
    }

    private InternalUserResponse toInternalUserResponse(User u) {
        return InternalUserResponse.builder()
                .userId(u.getId())
                .username(u.getUsername())
                .email(u.getEmail())
                .fullName(u.getFullName())
                .phone(u.getPhone())
                .active(u.isActive())
                .createdBy(u.getCreatedBy())
                .profileStatus(u.getProfileStatus())
                .roles(u.getRoles() != null ? u.getRoles().stream().map(Role::getName).collect(Collectors.toSet()) : Collections.emptySet())
                .build();
    }

    private void applyStudentProfileToAuthResponse(AuthResponse.AuthResponseBuilder builder, Map<String, Object> profile) {
        if (profile.get("id") != null) {
            builder.studentId(String.valueOf(profile.get("id")));
        }
        if (profile.get("oracleUserId") instanceof Number n) {
            builder.oracleUserId(n.longValue());
        }
        if (profile.get("fullName") != null && !String.valueOf(profile.get("fullName")).isBlank()) {
            builder.fullName(String.valueOf(profile.get("fullName")));
        }
        if (profile.get("phone") != null && !String.valueOf(profile.get("phone")).isBlank()) {
            builder.phone(String.valueOf(profile.get("phone")));
        }
        if (profile.get("rollNumber") != null) {
            builder.rollNumber(String.valueOf(profile.get("rollNumber")));
        }
        if (profile.get("department") != null) {
            builder.department(String.valueOf(profile.get("department")));
        }
        if (profile.get("yearOfStudy") instanceof Number y) {
            builder.yearOfStudy(y.intValue());
        }
        if (profile.get("roomNumber") != null) {
            builder.roomNumber(String.valueOf(profile.get("roomNumber")));
        }
        if (profile.get("hostelBlock") != null) {
            builder.hostelBlock(String.valueOf(profile.get("hostelBlock")));
        }
    }
}
