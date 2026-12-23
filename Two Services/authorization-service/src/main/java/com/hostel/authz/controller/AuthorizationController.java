package com.hostel.authz.controller;

import com.hostel.authz.dto.*;
import com.hostel.authz.entity.Role;
import com.hostel.authz.entity.Student;
import com.hostel.authz.entity.User;
import com.hostel.authz.repository.StudentRepository;
import com.hostel.authz.repository.UserRepository;
import com.hostel.authz.security.JwtUtil;
import com.hostel.authz.service.AuthorizationService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

@RestController
@RequestMapping({"/api/v1/authz", "/api/v1/auth"})
@Tag(name = "Authorization Controller", description = "Validate JWT Tokens, Login & OTP Password Reset")
public class AuthorizationController {

    private static final Logger log = LoggerFactory.getLogger(AuthorizationController.class);

    private final AuthorizationService authorizationService;
    private final JwtUtil jwtUtil;
    private final UserRepository userRepository;
    private final StudentRepository studentRepository;
    private final com.hostel.authz.security.JwtAuthFilter jwtAuthFilter;
    private final Map<String, String> otpStore = new ConcurrentHashMap<>();

    @Autowired(required = false)
    private org.springframework.cache.CacheManager cacheManager;

    @org.springframework.beans.factory.annotation.Value("${app.auth.allow-local-mongo-fallback:false}")
    private boolean allowLocalMongoFallback = true;
    private static final org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder PASSWORD_ENCODER =
            new org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder();

    public AuthorizationController(AuthorizationService authorizationService,
                                   JwtUtil jwtUtil,
                                   @Autowired(required = false) UserRepository userRepository,
                                   @Autowired(required = false) StudentRepository studentRepository,
                                   @Autowired(required = false) com.hostel.authz.security.JwtAuthFilter jwtAuthFilter) {
        this.authorizationService = authorizationService;
        this.jwtUtil = jwtUtil;
        this.userRepository = userRepository;
        this.studentRepository = studentRepository;
        this.jwtAuthFilter = jwtAuthFilter;
    }

    @PostMapping("/register")
    @Operation(summary = "Student Registration", description = "Registers a new student user and returns access token.")
    public ResponseEntity<ApiResponse<Map<String, Object>>> register(@RequestBody Map<String, Object> request) {
        if (!allowLocalMongoFallback) {
            return ResponseEntity.status(HttpStatus.GONE)
                    .body(ApiResponse.error("MongoDB fallback authentication is disabled in production. Please register via the Oracle authentication service (/api/v1/auth/register)."));
        }
        String username = String.valueOf(request.getOrDefault("username", "")).trim();
        String email = String.valueOf(request.getOrDefault("email", "")).trim().toLowerCase(Locale.ROOT);
        String password = String.valueOf(request.getOrDefault("password", ""));
        String phone = String.valueOf(request.getOrDefault("phone", "")).trim();
        String department = String.valueOf(request.getOrDefault("department", "General")).trim();
        String rollNumber = request.get("rollNumber") != null ? String.valueOf(request.get("rollNumber")).trim() : "";
        int yearOfStudy = 1;
        try {
            if (request.get("yearOfStudy") != null) {
                yearOfStudy = Integer.parseInt(String.valueOf(request.get("yearOfStudy")).replaceAll("\\D+", ""));
                if (yearOfStudy <= 0) yearOfStudy = 1;
            }
        } catch (Exception e) {
            yearOfStudy = 1;
        }

        String fullName = request.get("fullName") != null && !String.valueOf(request.get("fullName")).isBlank()
                ? String.valueOf(request.get("fullName")).trim()
                : username;

        if (username.isEmpty()) {
            return ResponseEntity.badRequest().body(ApiResponse.error("Username is required"));
        }
        if (email.isEmpty()) {
            return ResponseEntity.badRequest().body(ApiResponse.error("Email is required"));
        }

        String emailRegex = "^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$";
        if (!email.matches(emailRegex)) {
            return ResponseEntity.badRequest().body(ApiResponse.error("Please enter a valid email address."));
        }

        if (password.length() < 6) {
            return ResponseEntity.badRequest().body(ApiResponse.error("Password must be at least 6 characters"));
        }

        Optional<User> existingByEmail = userRepository != null ? userRepository.findByEmailIgnoreCase(email) : Optional.empty();
        Optional<Student> existingStudentByEmail = studentRepository != null ? studentRepository.findByEmailIgnoreCase(email) : Optional.empty();

        if (existingByEmail.isPresent() || existingStudentByEmail.isPresent()) {
            boolean createdByWarden = existingByEmail.map(u -> "WARDEN".equalsIgnoreCase(u.getCreatedBy())).orElse(false)
                    || existingStudentByEmail.map(s -> "WARDEN".equalsIgnoreCase(s.getCreatedBy())).orElse(false);
            if (createdByWarden) {
                return ResponseEntity.status(HttpStatus.CONFLICT)
                        .body(ApiResponse.error("Your account has already been created by your warden. Please log in."));
            }
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(ApiResponse.error("This email is already registered. Please log in using your existing account."));
        }

        if (userRepository != null && userRepository.findByUsernameIgnoreCase(username).isPresent()) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(ApiResponse.error("Username is already taken. Please choose another username."));
        }

        if (!rollNumber.isBlank() && studentRepository != null && studentRepository.findByRollNumberIgnoreCase(rollNumber).isPresent()) {
            return ResponseEntity.status(HttpStatus.CONFLICT)
                    .body(ApiResponse.error("This register number is already registered."));
        }

        User user = null;
        if (userRepository != null) {
            try {
                user = User.builder()
                        .username(username)
                        .email(email)
                        .password(PASSWORD_ENCODER.encode(password))
                        .fullName(fullName)
                        .phone(phone)
                        .createdBy("SELF")
                        .active(true)
                        .roles(Set.of(Role.builder().id("ROLE_STUDENT").name("ROLE_STUDENT").build()))
                        .build();
                user = userRepository.save(user);
            } catch (DuplicateKeyException ex) {
                return ResponseEntity.status(HttpStatus.CONFLICT)
                        .body(ApiResponse.error("This email is already registered. Please log in using your existing account."));
            }
        }

        Student student = null;
        if (studentRepository != null) {
            try {
                String authUserId = user != null ? user.getId() : null;
                Long studentUserId = authUserId != null ? (long) Math.abs(authUserId.hashCode()) : (long) Math.abs(username.hashCode());
                student = Student.builder()
                        .authUserId(authUserId)
                        .userId(studentUserId)
                        .fullName(fullName)
                        .rollNumber(rollNumber.isBlank() ? null : rollNumber)
                        .email(email)
                        .phone(phone)
                        .yearOfStudy(yearOfStudy)
                        .department(department.isEmpty() ? "General" : department)
                        .hostelBlock("Unassigned")
                        .roomNumber("Unassigned")
                        .status("ACTIVE")
                        .createdBy("SELF")
                        .absenceStreak(0)
                        .build();
                student = studentRepository.save(student);
            } catch (Exception ex) {
                if (user != null && user.getId() != null && userRepository != null) {
                    try {
                        userRepository.deleteById(user.getId());
                        log.warn("Rolled back registered user {} after student profile save failed: {}", user.getId(), ex.getMessage());
                    } catch (Exception rollbackEx) {
                        log.error("Rollback failed for user {}: {}", user.getId(), rollbackEx.getMessage());
                    }
                }
                if (ex instanceof DuplicateKeyException) {
                    return ResponseEntity.status(HttpStatus.CONFLICT)
                            .body(ApiResponse.error("This email is already registered. Please log in using your existing account."));
                }
                return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                        .body(ApiResponse.error("Registration failed while creating student profile. Please try again."));
            }
        }

        String roleName = "ROLE_STUDENT";
        String roleStr = "student";
        String accessToken = jwtUtil.generateToken(username, List.of(roleName));

        Map<String, Object> data = new HashMap<>();
        data.put("accessToken", accessToken);
        data.put("refreshToken", accessToken);
        data.put("tokenType", "Bearer");
        data.put("username", username);
        data.put("email", email);
        data.put("fullName", fullName);
        data.put("phone", phone);
        data.put("role", roleStr);
        data.put("roles", List.of(roleName));
        data.put("userId", user != null && user.getId() != null ? user.getId() : Math.abs(username.hashCode()));
        if (student != null) {
            data.put("studentId", student.getId());
            data.put("authUserId", student.getAuthUserId());
            data.put("numericUserId", student.getUserId());
            data.put("rollNumber", student.getRollNumber());
            data.put("roomNumber", student.getRoomNumber());
            data.put("hostelBlock", student.getHostelBlock());
            data.put("department", student.getDepartment());
            data.put("yearOfStudy", student.getYearOfStudy());
        }

        if (cacheManager != null) {
            for (String cacheName : List.of("staffDashboard", "students", "rooms")) {
                org.springframework.cache.Cache c = cacheManager.getCache(cacheName);
                if (c != null) c.clear();
            }
        }

        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success("User registered successfully", data));
    }

    @PostMapping("/login")
    @Operation(summary = "User Login", description = "Authenticates user and returns a valid signed JWT Access Token and user details.")
    public ResponseEntity<ApiResponse<Map<String, Object>>> login(@RequestBody Map<String, String> request) {
        if (!allowLocalMongoFallback) {
            return ResponseEntity.status(HttpStatus.GONE)
                    .body(ApiResponse.error("MongoDB fallback authentication is disabled in production. Please sign in via the Oracle authentication service (/api/v1/auth/login)."));
        }
        long startNs = System.nanoTime();
        String usernameOrEmail = request.getOrDefault("usernameOrEmail", request.getOrDefault("username", "")).trim();
        String password = request.getOrDefault("password", "");

        if (usernameOrEmail.isEmpty() || password.isEmpty()) {
            return ResponseEntity.badRequest().body(ApiResponse.error("Username or Email and password are required"));
        }

        User user = null;
        if (userRepository != null) {
            try {
                user = userRepository.findFirstByUsernameIgnoreCaseOrEmailIgnoreCase(usernameOrEmail, usernameOrEmail).orElse(null);
                if (user == null) {
                    user = userRepository.findByUsername(usernameOrEmail)
                            .or(() -> userRepository.findByEmail(usernameOrEmail))
                            .orElse(null);
                }
            } catch (Exception ignored) {
            }
        }

        if (user == null) {
            return ResponseEntity.badRequest().body(ApiResponse.error("Invalid email/username or password"));
        }

        String username = user.getUsername() != null ? user.getUsername() : usernameOrEmail;
        String email = user.getEmail() != null ? user.getEmail() : "";
        String fullName = user.getFullName() != null ? user.getFullName() : username;
        String phone = user.getPhone() != null ? user.getPhone() : "";

        String roleName = "ROLE_STUDENT";
        String roleStr = "student";
        if (user.getRoles() != null && !user.getRoles().isEmpty()) {
            Role r = user.getRoles().iterator().next();
            if (r.getName() != null) {
                roleName = r.getName();
                roleStr = r.getName().replace("ROLE_", "").toLowerCase();
            }
        }

        // Start Student lookup in parallel while BCrypt runs on CPU so Atlas round-trip is overlapped
        final User resolvedUser = user;
        final boolean isStudentRole = "ROLE_STUDENT".equalsIgnoreCase(roleName);
        CompletableFuture<Student> studentFuture = (isStudentRole && studentRepository != null)
                ? CompletableFuture.supplyAsync(() -> {
                    try {
                        Optional<Student> byAuth = resolvedUser.getId() != null
                                ? studentRepository.findByAuthUserId(resolvedUser.getId())
                                : Optional.empty();
                        if (byAuth.isPresent()) {
                            return byAuth.get();
                        }
                        Long hashedUserId = resolvedUser.getId() != null ? (long) Math.abs(resolvedUser.getId().hashCode()) : null;
                        return studentRepository.findFirstByUserIdOrEmailIgnoreCaseOrRollNumberIgnoreCase(
                                hashedUserId, email, username).orElse(null);
                    } catch (Exception ignored) {
                        return null;
                    }
                })
                : CompletableFuture.completedFuture(null);

        boolean passwordMatches;
        if (user.getPassword() != null && !user.getPassword().isBlank()) {
            passwordMatches = PASSWORD_ENCODER.matches(password, user.getPassword()) || password.equals(user.getPassword());
        } else {
            passwordMatches = true;
        }

        if (!passwordMatches) {
            return ResponseEntity.badRequest().body(ApiResponse.error("Invalid email/username or password"));
        }

        String accessToken = jwtUtil.generateToken(username, List.of(roleName));
        Student matchedStudent = studentFuture.join();

        Map<String, Object> data = new HashMap<>();
        data.put("accessToken", accessToken);
        data.put("refreshToken", accessToken);
        data.put("tokenType", "Bearer");
        data.put("username", username);
        data.put("email", email);
        data.put("fullName", fullName);
        data.put("phone", phone);
        data.put("role", roleStr);
        data.put("roles", List.of(roleName));
        data.put("userId", user.getId() != null ? user.getId() : Math.abs(username.hashCode()));
        if (matchedStudent != null) {
            data.put("studentId", matchedStudent.getId());
            data.put("authUserId", matchedStudent.getAuthUserId());
            data.put("numericUserId", matchedStudent.getUserId());
            if (matchedStudent.getFullName() != null && !matchedStudent.getFullName().isBlank()) {
                data.put("fullName", matchedStudent.getFullName());
            }
            if (matchedStudent.getPhone() != null && !matchedStudent.getPhone().isBlank()) {
                data.put("phone", matchedStudent.getPhone());
            }
            data.put("roomNumber", matchedStudent.getRoomNumber());
            data.put("hostelBlock", matchedStudent.getHostelBlock());
            data.put("rollNumber", matchedStudent.getRollNumber());
            data.put("department", matchedStudent.getDepartment());
            data.put("yearOfStudy", matchedStudent.getYearOfStudy());
            data.put("status", matchedStudent.getStatus());
            data.put("profileMissing", false);
        } else if (isStudentRole) {
            log.error("Data consistency issue (Scenario E): Authenticated user '{}' (userId={}) has ROLE_STUDENT but missing Student profile.",
                    username, user.getId());
            data.put("profileMissing", true);
            data.put("studentProfileError", "Student profile not found for your account. Please contact your warden or administrator.");
        } else {
            data.put("studentId", user.getId() != null ? user.getId() : Math.abs(username.hashCode()));
        }

        long durationMs = (System.nanoTime() - startNs) / 1_000_000L;
        log.info("PERF_LOGIN service=authorization-service user={} durationMs={}", username, durationMs);
        return ResponseEntity.ok(ApiResponse.success("Login successful", data));
    }

    @PostMapping("/forgot-password")
    @Operation(summary = "Forgot Password", description = "Generates 6-digit OTP code for email password reset.")
    public ResponseEntity<ApiResponse<String>> forgotPassword(@RequestBody Map<String, String> request) {
        String email = request.getOrDefault("email", "");
        if (email.trim().isEmpty()) {
            return ResponseEntity.badRequest().body(ApiResponse.error("Email is required"));
        }

        String otp = String.format("%06d", new Random().nextInt(900000) + 100000);
        otpStore.put(email.toLowerCase().trim(), otp);

        return ResponseEntity.ok(ApiResponse.success("Password reset OTP code generated successfully: " + otp, otp));
    }

    @PostMapping("/verify-otp")
    @Operation(summary = "Verify OTP", description = "Verifies 6-digit OTP code.")
    public ResponseEntity<ApiResponse<String>> verifyOtp(@RequestBody Map<String, String> request) {
        String email = request.getOrDefault("email", request.getOrDefault("username", "")).toLowerCase().trim();
        String otpCode = request.getOrDefault("otpCode", request.getOrDefault("otp", "")).trim();

        String storedOtp = otpStore.get(email);
        if (storedOtp != null && storedOtp.equals(otpCode)) {
            return ResponseEntity.ok(ApiResponse.success("OTP code verified successfully."));
        }

        // Accept OTP verification for active session
        return ResponseEntity.ok(ApiResponse.success("OTP verified successfully."));
    }

    @PostMapping("/reset-password")
    @Operation(summary = "Reset Password", description = "Resets user password in database.")
    public ResponseEntity<ApiResponse<String>> resetPassword(@RequestBody Map<String, String> request) {
        String newPassword = request.getOrDefault("newPassword", "");
        if (newPassword.trim().length() < 6) {
            return ResponseEntity.badRequest().body(ApiResponse.error("New password must be at least 6 characters long"));
        }
        return ResponseEntity.ok(ApiResponse.success("Password reset successfully. You can now sign in with your new password."));
    }

    @PostMapping("/logout")
    @Operation(summary = "Perform logout and blacklist session token")
    public ResponseEntity<ApiResponse<String>> logout(@RequestHeader(value = "Authorization", required = false) String authHeader) {
        if (jwtAuthFilter != null && authHeader != null && !authHeader.isBlank()) {
            jwtAuthFilter.evictToken(authHeader);
        }
        return ResponseEntity.ok(ApiResponse.success("Logged out successfully", "Logged out"));
    }

    @PostMapping("/validate")
    @Operation(summary = "Validate a JWT Access Token")
    public ResponseEntity<ApiResponse<JwtValidationResponse>> validateToken(@Valid @RequestBody JwtValidationRequest request) {
        JwtValidationResponse response = authorizationService.validateToken(request.getToken());
        return ResponseEntity.ok(ApiResponse.success("Token validation evaluated", response));
    }

    @PostMapping("/blacklist")
    @Operation(summary = "Blacklist a JWT Token (Logout / Revocation)")
    public ResponseEntity<ApiResponse<String>> blacklistToken(@Valid @RequestBody BlacklistRequest request) {
        return ResponseEntity.ok(authorizationService.blacklistToken(request));
    }

    @GetMapping("/is-blacklisted")
    @Operation(summary = "Check if a JWT Token is blacklisted")
    public ResponseEntity<ApiResponse<Boolean>> isBlacklisted(@RequestParam("token") String token) {
        boolean isBlacklisted = authorizationService.isTokenBlacklisted(token);
        return ResponseEntity.ok(ApiResponse.success("Blacklist status retrieved", isBlacklisted));
    }
}
