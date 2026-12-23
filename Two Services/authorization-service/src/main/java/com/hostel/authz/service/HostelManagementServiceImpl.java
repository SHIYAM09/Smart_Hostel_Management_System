package com.hostel.authz.service;

import com.hostel.authz.client.OracleAuthClient;
import com.hostel.authz.dto.*;
import com.hostel.authz.entity.*;
import com.hostel.authz.security.AuthenticatedUserDetails;
import com.hostel.authz.security.AuthorizationException;
import com.hostel.authz.security.BadRequestException;
import com.hostel.authz.security.DuplicateResourceException;
import com.hostel.authz.security.ResourceNotFoundException;
import com.hostel.authz.repository.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

@Service
public class HostelManagementServiceImpl implements HostelManagementService {

    private static final Logger log = LoggerFactory.getLogger(HostelManagementServiceImpl.class);
    private static final BCryptPasswordEncoder PASSWORD_ENCODER = new BCryptPasswordEncoder();
    private static final String EMAIL_REGEX = "^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$";

    private final UserRepository userRepository;
    private final StudentRepository studentRepository;
    private final WardenRepository wardenRepository;
    private final AdminRepository adminRepository;
    private final RoomRepository roomRepository;
    private final RoomAllocationRepository roomAllocationRepository;
    private final AttendanceRepository attendanceRepository;
    private final ComplaintRepository complaintRepository;
    private final FeedbackRepository feedbackRepository;
    private final VisitorRepository visitorRepository;
    private final VisitorLogRepository visitorLogRepository;
    private final LeaveRequestRepository leaveRequestRepository;
    private final MessMenuRepository messMenuRepository;
    private final MessFeedbackRepository messFeedbackRepository;
    private final FoodWastageRepository foodWastageRepository;
    private final ResourceItemRepository resourceItemRepository;
    private final UtilityMonitoringRepository utilityMonitoringRepository;
    private final NotificationRepository notificationRepository;
    private final HostelBlockRepository hostelBlockRepository;

    @Autowired(required = false)
    private MongoTemplate mongoTemplate;

    @Autowired(required = false)
    private CacheManager cacheManager;

    @Autowired(required = false)
    private OracleAuthClient oracleAuthClient;

    @org.springframework.beans.factory.annotation.Autowired
    public HostelManagementServiceImpl(UserRepository userRepository,
                                       StudentRepository studentRepository,
                                       WardenRepository wardenRepository,
                                       AdminRepository adminRepository,
                                       RoomRepository roomRepository,
                                       RoomAllocationRepository roomAllocationRepository,
                                       AttendanceRepository attendanceRepository,
                                       ComplaintRepository complaintRepository,
                                       FeedbackRepository feedbackRepository,
                                       VisitorRepository visitorRepository,
                                       VisitorLogRepository visitorLogRepository,
                                       LeaveRequestRepository leaveRequestRepository,
                                       MessMenuRepository messMenuRepository,
                                       MessFeedbackRepository messFeedbackRepository,
                                       FoodWastageRepository foodWastageRepository,
                                       ResourceItemRepository resourceItemRepository,
                                       UtilityMonitoringRepository utilityMonitoringRepository,
                                       NotificationRepository notificationRepository,
                                       HostelBlockRepository hostelBlockRepository) {
        this.userRepository = userRepository;
        this.studentRepository = studentRepository;
        this.wardenRepository = wardenRepository;
        this.adminRepository = adminRepository;
        this.roomRepository = roomRepository;
        this.roomAllocationRepository = roomAllocationRepository;
        this.attendanceRepository = attendanceRepository;
        this.complaintRepository = complaintRepository;
        this.feedbackRepository = feedbackRepository;
        this.visitorRepository = visitorRepository;
        this.visitorLogRepository = visitorLogRepository;
        this.leaveRequestRepository = leaveRequestRepository;
        this.messMenuRepository = messMenuRepository;
        this.messFeedbackRepository = messFeedbackRepository;
        this.foodWastageRepository = foodWastageRepository;
        this.resourceItemRepository = resourceItemRepository;
        this.utilityMonitoringRepository = utilityMonitoringRepository;
        this.notificationRepository = notificationRepository;
        this.hostelBlockRepository = hostelBlockRepository;
    }

    // --- STUDENT IDENTITY & OWNERSHIP RESOLUTION ---
    private static final long IDENTITY_CACHE_TTL_MS = 60_000L;
    private record CachedIdentity(StudentIdentity identity, long expiresAt) {}
    private final Map<String, CachedIdentity> identityCache = new ConcurrentHashMap<>();

    private void evictCaches(String... cacheNames) {
        if (cacheManager == null || cacheNames == null) return;
        for (String name : cacheNames) {
            Cache c = cacheManager.getCache(name);
            if (c != null) c.clear();
        }
    }

    private void evictIdentityCache() {
        identityCache.clear();
        evictCaches("students", "wardens", "rooms", "staffDashboard", "studentDashboard");
    }

    private record StudentIdentity(
            User user,
            Student student,
            String canonicalStudentId,
            Long numericUserId,
            String fullName,
            String email,
            String phone,
            String roomNumber,
            String hostelBlock,
            String rollNumber,
            Set<String> ownedIds
    ) {}

    private Long extractOracleUserIdFromSecurityContext() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getDetails() instanceof AuthenticatedUserDetails details) {
            return details.oracleUserId();
        }
        return null;
    }

    private StudentIdentity resolveStudentIdentity(String username) {
        if (username == null || username.isBlank()) {
            return new StudentIdentity(null, null, null, null, "Student User", "", "", "Unassigned", "Unassigned", "", Collections.emptySet());
        }

        String safe = username.trim();
        Long contextOracleUserId = extractOracleUserIdFromSecurityContext();
        String cacheKey = (contextOracleUserId != null ? contextOracleUserId + ":" : "") + safe.toLowerCase();
        long now = System.currentTimeMillis();
        CachedIdentity cached = identityCache.get(cacheKey);
        if (cached != null && cached.expiresAt() > now) {
            return cached.identity();
        }
        User user = userRepository.findByUsername(safe)
                .or(() -> userRepository.findByEmail(safe))
                .or(() -> userRepository.findByUsernameIgnoreCase(safe))
                .or(() -> userRepository.findByEmailIgnoreCase(safe))
                .orElse(null);

        String finalName = user != null && user.getFullName() != null && !user.getFullName().isBlank() ? user.getFullName().trim() : safe;
        String finalEmail = user != null && user.getEmail() != null && !user.getEmail().isBlank() ? user.getEmail().trim() : (safe.contains("@") ? safe : "");
        String finalPhone = user != null && user.getPhone() != null && !user.getPhone().isBlank() ? user.getPhone().trim() : "";

        Student student = null;
        if (contextOracleUserId != null) {
            student = studentRepository.findByOracleUserId(contextOracleUserId).orElse(null);
        }
        if (student == null && user != null && user.getId() != null) {
            student = studentRepository.findByAuthUserId(user.getId()).orElse(null);
            if (student == null) {
                long hashedUserId = (long) Math.abs(user.getId().hashCode());
                student = studentRepository.findByUserId(hashedUserId).orElse(null);
            }
        }
        if (student == null && !finalEmail.isBlank()) {
            student = studentRepository.findByEmailIgnoreCase(finalEmail).orElse(null);
        }
        if (student == null) {
            student = studentRepository.findByRollNumberIgnoreCase(safe).orElse(null);
        }
        if (student == null && user != null && user.getFullName() != null && !user.getFullName().isBlank() && !finalEmail.isBlank()) {
            student = studentRepository.findFirstByFullNameIgnoreCaseAndEmailIgnoreCase(user.getFullName().trim(), finalEmail)
                    .orElse(null);
        }

        Set<String> ownedIds = new LinkedHashSet<>();
        if (contextOracleUserId != null) {
            ownedIds.add(String.valueOf(contextOracleUserId));
        }
        if (student != null) {
            if (student.getId() != null && !student.getId().isBlank()) {
                ownedIds.add(student.getId().trim());
            }
            if (student.getOracleUserId() != null) {
                ownedIds.add(String.valueOf(student.getOracleUserId()));
            }
            if (student.getAuthUserId() != null && !student.getAuthUserId().isBlank()) {
                ownedIds.add(student.getAuthUserId().trim());
            }
            if (student.getUserId() != null) {
                ownedIds.add(String.valueOf(student.getUserId()));
            }
            if (student.getRollNumber() != null && !student.getRollNumber().isBlank()) {
                ownedIds.add(student.getRollNumber().trim());
            }
        }
        if (user != null && user.getId() != null && !user.getId().isBlank()) {
            ownedIds.add(user.getId().trim());
            ownedIds.add(String.valueOf((long) Math.abs(user.getId().hashCode())));
        }

        Long numericUserId = student != null && student.getOracleUserId() != null
                ? student.getOracleUserId()
                : (contextOracleUserId != null
                        ? contextOracleUserId
                        : (student != null && student.getUserId() != null
                                ? student.getUserId()
                                : (user != null && user.getId() != null
                                        ? (long) Math.abs(user.getId().hashCode())
                                        : (long) Math.abs(safe.hashCode()))));

        String canonicalId = (student != null && student.getId() != null && !student.getId().isBlank())
                ? student.getId().trim()
                : (user != null && user.getId() != null && !user.getId().isBlank()
                        ? user.getId().trim()
                        : String.valueOf(numericUserId));

        String roomNumber = (student != null && student.getRoomNumber() != null && !student.getRoomNumber().isBlank())
                ? student.getRoomNumber().trim()
                : "Unassigned";
        String hostelBlock = (student != null && student.getHostelBlock() != null && !student.getHostelBlock().isBlank())
                ? student.getHostelBlock().trim()
                : "Unassigned";
        String rollNumber = (student != null && student.getRollNumber() != null)
                ? student.getRollNumber().trim()
                : "";
        String displayName = (student != null && student.getFullName() != null && !student.getFullName().isBlank())
                ? student.getFullName().trim()
                : finalName;
        String displayEmail = (student != null && student.getEmail() != null && !student.getEmail().isBlank())
                ? student.getEmail().trim()
                : finalEmail;
        String displayPhone = (student != null && student.getPhone() != null && !student.getPhone().isBlank())
                ? student.getPhone().trim()
                : finalPhone;

        StudentIdentity result = new StudentIdentity(user, student, canonicalId, numericUserId, displayName, displayEmail, displayPhone, roomNumber, hostelBlock, rollNumber, Collections.unmodifiableSet(ownedIds));
        if (user != null || student != null) {
            if (identityCache.size() > 2000) {
                identityCache.clear();
            }
            identityCache.put(cacheKey, new CachedIdentity(result, now + IDENTITY_CACHE_TTL_MS));
        }
        return result;
    }

    private Set<String> resolveIdsForStudentIdentifier(String identifier) {
        if (identifier == null || identifier.isBlank()) {
            return Collections.emptySet();
        }
        String safe = identifier.trim();
        Set<String> ids = new LinkedHashSet<>();
        ids.add(safe);

        Student student = studentRepository.findById(safe)
                .or(() -> studentRepository.findByRollNumberIgnoreCase(safe))
                .orElseGet(() -> {
                    try {
                        long num = Long.parseLong(safe);
                        return studentRepository.findByUserId(num).orElse(null);
                    } catch (NumberFormatException e) {
                        return null;
                    }
                });

        if (student == null) {
            User u = userRepository.findById(safe).orElse(null);
            if (u != null) {
                student = studentRepository.findByAuthUserId(u.getId())
                        .or(() -> studentRepository.findByUserId((long) Math.abs(u.getId().hashCode())))
                        .or(() -> u.getEmail() != null ? studentRepository.findByEmailIgnoreCase(u.getEmail()) : Optional.empty())
                        .orElse(null);
            }
        }

        if (student != null) {
            if (student.getId() != null && !student.getId().isBlank()) ids.add(student.getId().trim());
            if (student.getAuthUserId() != null && !student.getAuthUserId().isBlank()) ids.add(student.getAuthUserId().trim());
            if (student.getUserId() != null) ids.add(String.valueOf(student.getUserId()));
            if (student.getRollNumber() != null && !student.getRollNumber().isBlank()) ids.add(student.getRollNumber().trim());
        }
        return ids;
    }

    private boolean isStudentOnly(Authentication auth) {
        return auth != null && auth.isAuthenticated() &&
                auth.getAuthorities().stream().anyMatch(a -> "ROLE_STUDENT".equals(a.getAuthority())) &&
                auth.getAuthorities().stream().noneMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()) || "ROLE_WARDEN".equals(a.getAuthority()));
    }

    @Override
    public void assertStudentOwnsIdentifier(String username, String requestedIdentifier) {
        if (requestedIdentifier == null || requestedIdentifier.isBlank() || "me".equalsIgnoreCase(requestedIdentifier.trim())) {
            return;
        }
        StudentIdentity identity = resolveStudentIdentity(username);
        String trimmed = requestedIdentifier.trim();
        boolean owns = identity.ownedIds().stream().anyMatch(id -> id.equalsIgnoreCase(trimmed));
        if (!owns) {
            throw new AuthorizationException("Access denied: You can only access your own student records.");
        }
    }

    @Override
    public boolean isStudentOwnerOfRecord(String username, String recordStudentId) {
        if (recordStudentId == null || recordStudentId.isBlank()) {
            return false;
        }
        StudentIdentity identity = resolveStudentIdentity(username);
        String trimmed = recordStudentId.trim();
        return identity.ownedIds().stream().anyMatch(id -> id.equalsIgnoreCase(trimmed));
    }

    // --- STUDENTS ---
    @Override
    public StudentDto createStudent(CreateStudentRequest request) {
        String email = request.getEmail() != null ? request.getEmail().trim().toLowerCase(Locale.ROOT) : "";
        String rollNumber = request.getRollNumber() != null ? request.getRollNumber().trim() : "";
        String fullName = request.getFullName() != null ? request.getFullName().trim() : "";
        String phone = request.getPhone() != null ? request.getPhone().trim() : "";
        String department = (request.getDepartment() != null && !request.getDepartment().isBlank()) ? request.getDepartment().trim() : "General";
        int yearOfStudy = (request.getYearOfStudy() != null && request.getYearOfStudy() > 0) ? request.getYearOfStudy() : 1;
        String roomNumber = (request.getRoomNumber() != null && !request.getRoomNumber().isBlank()) ? request.getRoomNumber().trim() : "Unassigned";
        String hostelBlock = resolveHostelBlock(roomNumber, request.getHostelBlock());
        String status = (request.getStatus() != null && !request.getStatus().isBlank()) ? request.getStatus().trim().toUpperCase(Locale.ROOT) : "ACTIVE";

        if (fullName.isBlank()) {
            throw new BadRequestException("Student name is required.");
        }
        if (rollNumber.isBlank()) {
            throw new BadRequestException("Register/Roll number is required.");
        }

        // DUAL-DATABASE ORCHESTRATION (Oracle Authentication Service + MongoDB Student Profile)
        if (oracleAuthClient != null && oracleAuthClient.isConfigured()) {
            if (email.isBlank()) {
                throw new BadRequestException("Student email is required.");
            }
            if (!email.matches(EMAIL_REGEX)) {
                throw new BadRequestException("Please enter a valid email address.");
            }
            String rawPassword = request.getPassword() != null ? request.getPassword() : "";
            if (rawPassword.length() < 6) {
                throw new BadRequestException("Password must be at least 6 characters.");
            }

            if (studentRepository.findByEmailIgnoreCase(email).isPresent()) {
                throw new DuplicateResourceException("A user with this email is already registered.");
            }
            if (studentRepository.findByRollNumberIgnoreCase(rollNumber).isPresent()) {
                throw new DuplicateResourceException("A student with this register number is already registered.");
            }

            // STEP A: Create (or idempotently resume PENDING_PROFILE) Oracle user account
            Map<String, Object> oracleUser = oracleAuthClient.provisionStudentUser(request, email);
            Object rawOracleId = oracleUser.get("userId");
            if (!(rawOracleId instanceof Number n)) {
                throw new IllegalStateException("Oracle provisioning did not return a numeric userId.");
            }
            Long oracleUserId = n.longValue();

            // STEP B: Check idempotently if MongoDB student profile already linked to this oracleUserId
            Optional<Student> existingLinked = studentRepository.findByOracleUserId(oracleUserId);
            if (existingLinked.isPresent()) {
                oracleAuthClient.markOracleProfileActive(oracleUserId);
                evictIdentityCache();
                StudentDto existingDto = mapToStudentDto(existingLinked.get());
                existingDto.setProfileStatus("ACTIVE");
                return existingDto;
            }

            Student student = Student.builder()
                    .oracleUserId(oracleUserId)
                    .userId(oracleUserId)
                    .fullName(fullName)
                    .email(email)
                    .phone(phone)
                    .rollNumber(rollNumber)
                    .department(department)
                    .yearOfStudy(yearOfStudy)
                    .hostelBlock(hostelBlock)
                    .roomNumber(roomNumber)
                    .status(status)
                    .createdBy("WARDEN")
                    .absenceStreak(0)
                    .build();

            Student saved;
            try {
                saved = studentRepository.save(student);
            } catch (DuplicateKeyException dk) {
                log.error("CROSS_DB_PARTIAL_FAILURE DuplicateKey while creating MongoDB student for oracleUserId={}: {}", oracleUserId, dk.getMessage());
                throw new DuplicateResourceException("A student profile with this Oracle user ID, email, or register number already exists.");
            } catch (Exception ex) {
                // Retain recoverable PENDING_PROFILE in Oracle rather than deleting records
                log.error("CROSS_DB_PARTIAL_FAILURE MongoDB profile creation failed after Oracle userId={} was created (status=PENDING_PROFILE). Safe retry enabled. Error: {}",
                        oracleUserId, ex.getMessage());
                throw new BadRequestException("Oracle authentication user created (pending profile completion), but MongoDB student profile save failed. Please retry with the same details to complete setup.");
            }

            // STEP C: Mark Oracle user profileStatus ACTIVE
            try {
                oracleAuthClient.markOracleProfileActive(oracleUserId);
            } catch (Exception statusEx) {
                log.warn("Student saved in MongoDB (id={}, oracleUserId={}), but marking Oracle status ACTIVE deferred: {}",
                        saved.getId(), oracleUserId, statusEx.getMessage());
            }

            evictIdentityCache();
            log.info("Dual-DB student created: mongoId={}, oracleUserId={}, rollNumber={}, email={}",
                    saved.getId(), oracleUserId, saved.getRollNumber(), saved.getEmail());
            StudentDto dto = mapToStudentDto(saved);
            dto.setProfileStatus("ACTIVE");
            return dto;
        }

        // Fallback single-service flow ONLY when OracleAuthClient URL is not configured (e.g., isolated unit tests)
        User user = null;
        if (request.getAuthUserId() != null && !request.getAuthUserId().isBlank()) {
            user = userRepository.findById(request.getAuthUserId().trim()).orElse(null);
        } else if (request.getUserId() != null) {
            user = userRepository.findById(String.valueOf(request.getUserId())).orElse(null);
        }

        if (user == null) {
            if (email.isBlank()) {
                throw new BadRequestException("Student email is required.");
            }
            if (!email.matches(EMAIL_REGEX)) {
                throw new BadRequestException("Please enter a valid email address.");
            }
            String rawPassword = request.getPassword() != null ? request.getPassword() : "";
            if (rawPassword.length() < 6) {
                throw new BadRequestException("Password must be at least 6 characters.");
            }
        } else if (email.isBlank() && user.getEmail() != null) {
            email = user.getEmail().trim().toLowerCase(Locale.ROOT);
        }

        // Prevent duplicate accounts across auth users and student profiles (Scenario A)
        if (!email.isBlank()) {
            boolean emailExistsInUsers = user == null && userRepository.findByEmailIgnoreCase(email).isPresent();
            boolean emailExistsInStudents = studentRepository.findByEmailIgnoreCase(email).isPresent();
            if (emailExistsInUsers || emailExistsInStudents) {
                throw new DuplicateResourceException("A user with this email is already registered.");
            }
        }
        if (studentRepository.findByRollNumberIgnoreCase(rollNumber).isPresent()) {
            throw new DuplicateResourceException("A student with this register number is already registered.");
        }

        boolean createdAuthUser = false;
        if (user == null) {
            String requestedUsername = request.getUsername() != null ? request.getUsername().trim() : "";
            String candidateUsername = requestedUsername.isBlank() ? email : requestedUsername;
            if (userRepository.findByUsernameIgnoreCase(candidateUsername).isPresent()) {
                if (!requestedUsername.isBlank()) {
                    throw new DuplicateResourceException("A user with this username is already registered.");
                }
                candidateUsername = email + "_" + System.currentTimeMillis();
            }

            User newUser = User.builder()
                    .username(candidateUsername)
                    .email(email)
                    .password(PASSWORD_ENCODER.encode(request.getPassword()))
                    .fullName(fullName)
                    .phone(phone)
                    .createdBy("WARDEN")
                    .active(true)
                    .roles(Set.of(Role.builder().id("ROLE_STUDENT").name("ROLE_STUDENT").build()))
                    .build();

            try {
                user = userRepository.save(newUser);
                createdAuthUser = true;
            } catch (DuplicateKeyException ex) {
                throw new DuplicateResourceException("A user with this email is already registered.");
            }
        }

        String linkedAuthUserId = user.getId();
        Long numericUserId = request.getUserId() != null
                ? request.getUserId()
                : (linkedAuthUserId != null ? (long) Math.abs(linkedAuthUserId.hashCode()) : (long) Math.abs(email.hashCode()));
        String effectiveEmail = !email.isBlank() ? email : (user.getEmail() != null ? user.getEmail().trim().toLowerCase(Locale.ROOT) : null);
        String effectivePhone = !phone.isBlank() ? phone : user.getPhone();

        Student student = Student.builder()
                .authUserId(linkedAuthUserId)
                .userId(numericUserId)
                .fullName(fullName)
                .email(effectiveEmail)
                .phone(effectivePhone)
                .rollNumber(rollNumber)
                .department(department)
                .yearOfStudy(yearOfStudy)
                .hostelBlock(hostelBlock)
                .roomNumber(roomNumber)
                .status(status)
                .createdBy("WARDEN")
                .absenceStreak(0)
                .build();

        try {
            Student saved = studentRepository.save(student);
            evictIdentityCache();
            log.info("Warden created student account and profile: rollNumber={}, email={}, authUserId={}",
                    saved.getRollNumber(), saved.getEmail(), saved.getAuthUserId());
            return mapToStudentDto(saved);
        } catch (Exception ex) {
            if (createdAuthUser && linkedAuthUserId != null) {
                try {
                    userRepository.deleteById(linkedAuthUserId);
                    log.warn("Rolled back created auth user {} after student profile save failure: {}", linkedAuthUserId, ex.getMessage());
                } catch (Exception rollbackEx) {
                    log.error("Failed to roll back auth user {} after student profile save error: {}", linkedAuthUserId, rollbackEx.getMessage());
                }
            }
            if (ex instanceof DuplicateKeyException) {
                throw new DuplicateResourceException("A user with this email or register number is already registered.");
            }
            throw ex;
        }
    }

    @Override
    public StudentDto createOrLinkStudentFromAuth(CreateStudentRequest request) {
        Long oracleUserId = request.getOracleUserId() != null ? request.getOracleUserId() : request.getUserId();
        if (oracleUserId == null) {
            throw new BadRequestException("oracleUserId is required to link student profile.");
        }
        Optional<Student> existingByOracle = studentRepository.findByOracleUserId(oracleUserId);
        if (existingByOracle.isPresent()) {
            return mapToStudentDto(existingByOracle.get());
        }

        String normalizedEmail = request.getEmail() != null ? request.getEmail().trim().toLowerCase(Locale.ROOT) : "";
        if (!normalizedEmail.isBlank()) {
            Optional<Student> existingByEmail = studentRepository.findByEmailIgnoreCase(normalizedEmail);
            if (existingByEmail.isPresent()) {
                Student existing = existingByEmail.get();
                if (existing.getOracleUserId() == null) {
                    existing.setOracleUserId(oracleUserId);
                    existing.setUserId(oracleUserId);
                    Student saved = studentRepository.save(existing);
                    evictIdentityCache();
                    return mapToStudentDto(saved);
                }
                return mapToStudentDto(existing);
            }
        }

        String roll = (request.getRollNumber() != null && !request.getRollNumber().isBlank())
                ? request.getRollNumber().trim()
                : null;
        if (roll != null && studentRepository.findByRollNumberIgnoreCase(roll).isPresent()) {
            throw new DuplicateResourceException("A student with this register number already exists.");
        }

        String room = (request.getRoomNumber() != null && !request.getRoomNumber().isBlank()) ? request.getRoomNumber().trim() : "Unassigned";
        String block = (request.getHostelBlock() != null && !request.getHostelBlock().isBlank())
                ? request.getHostelBlock().trim()
                : resolveHostelBlock(room, "Unassigned");

        Student student = Student.builder()
                .oracleUserId(oracleUserId)
                .userId(oracleUserId)
                .fullName(request.getFullName() != null && !request.getFullName().isBlank() ? request.getFullName().trim() : normalizedEmail)
                .email(normalizedEmail.isBlank() ? null : normalizedEmail)
                .phone(request.getPhone() != null ? request.getPhone().trim() : "")
                .rollNumber(roll)
                .department(request.getDepartment() != null && !request.getDepartment().isBlank() ? request.getDepartment().trim() : "General")
                .yearOfStudy(request.getYearOfStudy() != null && request.getYearOfStudy() > 0 ? request.getYearOfStudy() : 1)
                .roomNumber(room)
                .hostelBlock(block)
                .status("ACTIVE")
                .createdBy("SELF")
                .absenceStreak(0)
                .build();

        Student saved = studentRepository.save(student);
        evictIdentityCache();
        return mapToStudentDto(saved);
    }

    @Override
    public StudentDto getStudentByOracleUserId(Long oracleUserId) {
        if (oracleUserId == null) {
            throw new BadRequestException("oracleUserId is required.");
        }
        Student student = studentRepository.findByOracleUserId(oracleUserId).orElse(null);
        if (student == null) {
            log.error("Data consistency issue (Scenario E): No MongoDB student profile linked to oracleUserId={}.", oracleUserId);
            throw new ResourceNotFoundException("Student profile not found for your account. Please contact your warden or administrator.");
        }
        return mapToStudentDto(student);
    }

    @Override
    public StudentDto updateStudent(String id, StudentDto dto) {
        Student student = studentRepository.findById(id)
                .orElseGet(() -> studentRepository.findAll().stream()
                        .filter(s -> id.equalsIgnoreCase(s.getId()) || (s.getRollNumber() != null && id.equalsIgnoreCase(s.getRollNumber())))
                        .findFirst()
                        .orElseThrow(() -> new ResourceNotFoundException("Student not found with id: " + id)));

        String previousEmail = student.getEmail();
        if (dto.getEmail() != null && !dto.getEmail().isBlank()) {
            String normalizedEmail = dto.getEmail().trim().toLowerCase(Locale.ROOT);
            if (!normalizedEmail.matches(EMAIL_REGEX)) {
                throw new BadRequestException("Please enter a valid email address.");
            }
            studentRepository.findByEmailIgnoreCase(normalizedEmail).ifPresent(other -> {
                if (!Objects.equals(other.getId(), student.getId())) {
                    throw new DuplicateResourceException("A user with this email is already registered.");
                }
            });
            userRepository.findByEmailIgnoreCase(normalizedEmail).ifPresent(otherUser -> {
                if (student.getAuthUserId() == null || !Objects.equals(otherUser.getId(), student.getAuthUserId())) {
                    throw new DuplicateResourceException("A user with this email is already registered.");
                }
            });
            student.setEmail(normalizedEmail);
        }
        if (dto.getRollNumber() != null && !dto.getRollNumber().isBlank()) {
            String normalizedRoll = dto.getRollNumber().trim();
            studentRepository.findByRollNumberIgnoreCase(normalizedRoll).ifPresent(other -> {
                if (!Objects.equals(other.getId(), student.getId())) {
                    throw new DuplicateResourceException("A student with this register number is already registered.");
                }
            });
            student.setRollNumber(normalizedRoll);
        }
        if (dto.getFullName() != null) student.setFullName(dto.getFullName().trim());
        if (dto.getDepartment() != null) student.setDepartment(dto.getDepartment().trim());
        if (dto.getYearOfStudy() != null) student.setYearOfStudy(dto.getYearOfStudy());
        if (dto.getHostelBlock() != null) student.setHostelBlock(dto.getHostelBlock().trim());
        if (dto.getRoomNumber() != null) student.setRoomNumber(dto.getRoomNumber().trim());
        if (dto.getPhone() != null) student.setPhone(dto.getPhone().trim());
        if (dto.getStatus() != null) student.setStatus(dto.getStatus().trim().toUpperCase(Locale.ROOT));

        Student saved = studentRepository.save(student);

        User linkedUser = null;
        if (saved.getAuthUserId() != null && !saved.getAuthUserId().isBlank()) {
            linkedUser = userRepository.findById(saved.getAuthUserId()).orElse(null);
        } else if (previousEmail != null && !previousEmail.isBlank()) {
            linkedUser = userRepository.findByEmailIgnoreCase(previousEmail).orElse(null);
        }
        if (linkedUser != null) {
            if (saved.getFullName() != null && !saved.getFullName().isBlank()) linkedUser.setFullName(saved.getFullName());
            if (saved.getPhone() != null) linkedUser.setPhone(saved.getPhone());
            if (saved.getEmail() != null && !saved.getEmail().isBlank()) linkedUser.setEmail(saved.getEmail());
            userRepository.save(linkedUser);
        }
        if (oracleAuthClient != null && oracleAuthClient.isConfigured() && saved.getOracleUserId() != null) {
            oracleAuthClient.syncOracleUserBasicInfo(saved.getOracleUserId(), saved.getFullName(), saved.getPhone(), saved.getEmail());
        }

        evictIdentityCache();
        return mapToStudentDto(saved);
    }

    @Override
    public StudentDto updateMyProfile(String username, StudentDto dto) {
        StudentIdentity identity = resolveStudentIdentity(username);
        Student student = identity.student();
        if (student == null) {
            log.error("Data consistency issue (Scenario E): User '{}' attempted profile update with missing Student profile.", username);
            throw new ResourceNotFoundException("Student profile not found for your account. Please contact your warden or administrator.");
        }

        // Only update student-editable fields; never let students change id, authUserId, userId, rollNumber, status, createdBy, or role
        if (dto.getFullName() != null && !dto.getFullName().isBlank()) student.setFullName(dto.getFullName().trim());
        if (dto.getDepartment() != null && !dto.getDepartment().isBlank()) student.setDepartment(dto.getDepartment().trim());
        if (dto.getYearOfStudy() != null && dto.getYearOfStudy() > 0) student.setYearOfStudy(dto.getYearOfStudy());
        if (dto.getHostelBlock() != null && !dto.getHostelBlock().isBlank()) student.setHostelBlock(dto.getHostelBlock().trim());
        if (dto.getRoomNumber() != null && !dto.getRoomNumber().isBlank()) student.setRoomNumber(dto.getRoomNumber().trim());
        if (dto.getPhone() != null) student.setPhone(dto.getPhone().trim());
        if (dto.getEmail() != null && !dto.getEmail().isBlank()) {
            String normalizedEmail = dto.getEmail().trim().toLowerCase(Locale.ROOT);
            if (!normalizedEmail.matches(EMAIL_REGEX)) {
                throw new BadRequestException("Please enter a valid email address.");
            }
            if (!normalizedEmail.equalsIgnoreCase(student.getEmail() != null ? student.getEmail() : "")) {
                String currentStudentId = student.getId();
                String currentUserId = identity.user() != null ? identity.user().getId() : null;
                studentRepository.findByEmailIgnoreCase(normalizedEmail).ifPresent(other -> {
                    if (!Objects.equals(other.getId(), currentStudentId)) {
                        throw new DuplicateResourceException("This email is already registered to another account.");
                    }
                });
                userRepository.findByEmailIgnoreCase(normalizedEmail).ifPresent(otherUser -> {
                    if (currentUserId == null || !Objects.equals(otherUser.getId(), currentUserId)) {
                        throw new DuplicateResourceException("This email is already registered to another account.");
                    }
                });
                student.setEmail(normalizedEmail);
            }
        }

        Student saved = studentRepository.save(student);

        if (identity.user() != null) {
            User user = identity.user();
            if (saved.getFullName() != null && !saved.getFullName().isBlank()) user.setFullName(saved.getFullName());
            if (saved.getPhone() != null) user.setPhone(saved.getPhone());
            if (saved.getEmail() != null && !saved.getEmail().isBlank()) user.setEmail(saved.getEmail());
            userRepository.save(user);
        }
        if (oracleAuthClient != null && oracleAuthClient.isConfigured() && saved.getOracleUserId() != null) {
            oracleAuthClient.syncOracleUserBasicInfo(saved.getOracleUserId(), saved.getFullName(), saved.getPhone(), saved.getEmail());
        }

        evictIdentityCache();
        return mapToStudentDto(saved);
    }

    @Override
    public void deleteStudent(String id) {
        Student student = studentRepository.findById(id)
                .orElseGet(() -> studentRepository.findAll().stream()
                        .filter(s -> id.equalsIgnoreCase(s.getId()) || (s.getRollNumber() != null && id.equalsIgnoreCase(s.getRollNumber())))
                        .findFirst().orElse(null));
        if (student != null) {
            studentRepository.delete(student);
        } else if (studentRepository.existsById(id)) {
            studentRepository.deleteById(id);
        }
        evictIdentityCache();
    }

    @Override
    public StudentDto getStudentById(String id) {
        return studentRepository.findById(id)
                .or(() -> studentRepository.findAll().stream()
                        .filter(s -> id.equalsIgnoreCase(s.getId()) || (s.getRollNumber() != null && id.equalsIgnoreCase(s.getRollNumber())))
                        .findFirst())
                .map(this::mapToStudentDto)
                .orElseThrow(() -> new ResourceNotFoundException("Student not found with id: " + id));
    }

    @Override
    public StudentDto getMyStudentProfile(String username) {
        StudentIdentity identity = resolveStudentIdentity(username);
        if (identity.student() == null) {
            log.error("Data consistency issue (Scenario E): Authenticated user '{}' (authUserId={}) does not have a linked Student profile.",
                    username, identity.user() != null ? identity.user().getId() : null);
            throw new ResourceNotFoundException("Student profile not found for your account. Please contact your warden or administrator.");
        }
        return getStudentByUsername(username);
    }

    @Override
    public StudentDto getStudentByUsername(String username) {
        StudentIdentity identity = resolveStudentIdentity(username);
        if (identity.student() != null) {
            Student student = identity.student();
            boolean dirty = false;
            if ((student.getFullName() == null || student.getFullName().isBlank()) && identity.fullName() != null && !identity.fullName().isBlank()) {
                student.setFullName(identity.fullName());
                dirty = true;
            }
            if ((student.getEmail() == null || student.getEmail().isBlank()) && identity.email() != null && !identity.email().isBlank()) {
                student.setEmail(identity.email());
                dirty = true;
            }
            if ((student.getPhone() == null || student.getPhone().isBlank()) && identity.phone() != null && !identity.phone().isBlank()) {
                student.setPhone(identity.phone());
                dirty = true;
            }
            if (dirty) {
                student = studentRepository.save(student);
            }
            return mapToStudentDto(student);
        }

        // Return transient DTO strictly for this authenticated user without falling back to any other student
        return StudentDto.builder()
                .id(identity.user() != null ? identity.user().getId() : null)
                .userId(identity.numericUserId())
                .fullName(identity.fullName())
                .email(identity.email())
                .phone(identity.phone())
                .rollNumber("")
                .roomNumber("Unassigned")
                .hostelBlock("Unassigned")
                .department("General")
                .status("ACTIVE")
                .build();
    }

    @Override
    @Cacheable(cacheNames = "students", key = "'all'")
    public List<StudentDto> getAllStudents() {
        return studentRepository.findAll().stream().map(this::mapToStudentDto).collect(Collectors.toList());
    }

    @Override
    public List<StudentDto> getAllStudents(Integer page, Integer size) {
        if (page != null && size != null && page >= 0 && size > 0) {
            return studentRepository.findAll(PageRequest.of(page, Math.min(size, 200)))
                    .getContent().stream().map(this::mapToStudentDto).collect(Collectors.toList());
        }
        return getAllStudents();
    }

    @Override
    public List<StudentDto> searchStudents(String query) {
        if (query == null || query.isBlank()) {
            return getAllStudents();
        }
        String q = query.toLowerCase();
        return studentRepository.findAll().stream()
                .filter(s -> (s.getRollNumber() != null && s.getRollNumber().toLowerCase().contains(q)) ||
                        (s.getFullName() != null && s.getFullName().toLowerCase().contains(q)) ||
                        (s.getDepartment() != null && s.getDepartment().toLowerCase().contains(q)) ||
                        (s.getHostelBlock() != null && s.getHostelBlock().toLowerCase().contains(q)))
                .map(this::mapToStudentDto)
                .collect(Collectors.toList());
    }

    // --- WARDENS ---
    @Override
    public WardenDto createWarden(WardenDto dto) {
        User user = dto.getUserId() != null ? userRepository.findById(String.valueOf(dto.getUserId())).orElse(null) : null;

        String name = dto.getFullName() != null && !dto.getFullName().isBlank() ? dto.getFullName() : dto.getName();
        if (name == null || name.isBlank()) {
            name = user != null && user.getFullName() != null ? user.getFullName() : (dto.getUsername() != null ? dto.getUsername() : "Surya R");
        }

        String block = dto.getHostelBlock() != null && !dto.getHostelBlock().isBlank() ? dto.getHostelBlock() : dto.getBlock();
        if (block == null || block.isBlank()) {
            block = "Block D";
        }

        String status = dto.getStatus() != null && !dto.getStatus().isBlank() ? dto.getStatus().toUpperCase() : "ACTIVE";

        Warden warden = Warden.builder()
                .userId(dto.getUserId())
                .username(dto.getUsername() != null ? dto.getUsername() : (dto.getEmail() != null ? dto.getEmail().split("@")[0] : "warden"))
                .fullName(name)
                .email(dto.getEmail() != null ? dto.getEmail() : (user != null ? user.getEmail() : null))
                .phone(dto.getPhone() != null ? dto.getPhone() : (user != null ? user.getPhone() : null))
                .hostelBlock(block)
                .officePhone(dto.getOfficePhone())
                .status(status)
                .studentsManaged(dto.getStudentsManaged() != null ? dto.getStudentsManaged() : 0)
                .build();

        Warden saved = wardenRepository.save(warden);
        evictCaches("wardens", "staffDashboard");
        return mapToWardenDto(saved);
    }

    @Override
    public WardenDto updateWarden(String id, WardenDto dto) {
        Warden warden = wardenRepository.findById(id)
                .orElseGet(() -> wardenRepository.findAll().stream()
                        .filter(w -> id.equalsIgnoreCase(w.getId()) || (w.getEmail() != null && id.equalsIgnoreCase(w.getEmail())) || (w.getUsername() != null && id.equalsIgnoreCase(w.getUsername())))
                        .findFirst()
                        .orElseGet(() -> wardenRepository.findAll().stream().findFirst().orElse(null)));

        String name = dto.getFullName() != null && !dto.getFullName().isBlank() ? dto.getFullName() : dto.getName();

        if (warden == null) {
            String block = dto.getHostelBlock() != null && !dto.getHostelBlock().isBlank() ? dto.getHostelBlock() : dto.getBlock();
            warden = Warden.builder()
                    .username("warden")
                    .fullName(name != null ? name : "Surya R")
                    .email(dto.getEmail() != null ? dto.getEmail() : "warden@kce.ac.in")
                    .phone(dto.getPhone() != null ? dto.getPhone() : "6912587432")
                    .hostelBlock(block != null ? block : "Block D")
                    .status("ACTIVE")
                    .studentsManaged(0)
                    .build();
        } else {
            if (name != null && !name.isBlank()) warden.setFullName(name);

            String block = dto.getHostelBlock() != null && !dto.getHostelBlock().isBlank() ? dto.getHostelBlock() : dto.getBlock();
            if (block != null && !block.isBlank()) warden.setHostelBlock(block);

            if (dto.getEmail() != null && !dto.getEmail().isBlank()) warden.setEmail(dto.getEmail());
            if (dto.getPhone() != null && !dto.getPhone().isBlank()) warden.setPhone(dto.getPhone());
            if (dto.getOfficePhone() != null && !dto.getOfficePhone().isBlank()) warden.setOfficePhone(dto.getOfficePhone());
            if (dto.getStatus() != null && !dto.getStatus().isBlank()) warden.setStatus(dto.getStatus().toUpperCase());
            if (dto.getStudentsManaged() != null) warden.setStudentsManaged(dto.getStudentsManaged());
        }

        String uname = warden.getUsername();
        User wardenUser = userRepository.findByUsername(uname != null ? uname : "warden").orElse(null);
        if (wardenUser != null) {
            if (name != null && !name.isBlank()) wardenUser.setFullName(name);
            if (dto.getEmail() != null && !dto.getEmail().isBlank()) wardenUser.setEmail(dto.getEmail());
            if (dto.getPhone() != null && !dto.getPhone().isBlank()) wardenUser.setPhone(dto.getPhone());
            userRepository.save(wardenUser);
        }

        Warden saved = wardenRepository.save(warden);
        evictCaches("wardens", "staffDashboard");
        return mapToWardenDto(saved);
    }

    @Override
    public void deleteWarden(String id) {
        Warden warden = wardenRepository.findById(id)
                .orElseGet(() -> wardenRepository.findAll().stream()
                        .filter(w -> id.equalsIgnoreCase(w.getId()) || (w.getEmail() != null && id.equalsIgnoreCase(w.getEmail())))
                        .findFirst().orElse(null));
        if (warden != null) {
            wardenRepository.delete(warden);
        } else if (wardenRepository.existsById(id)) {
            wardenRepository.deleteById(id);
        }
        evictCaches("wardens", "staffDashboard");
    }

    @Override
    public WardenDto getWardenById(String id) {
        return wardenRepository.findById(id)
                .or(() -> wardenRepository.findAll().stream()
                        .filter(w -> id.equalsIgnoreCase(w.getId()) || (w.getEmail() != null && id.equalsIgnoreCase(w.getEmail())))
                        .findFirst())
                .map(this::mapToWardenDto)
                .orElseThrow(() -> new ResourceNotFoundException("Warden not found with id: " + id));
    }

    @Override
    @Cacheable(cacheNames = "wardens", key = "'all'")
    public List<WardenDto> getAllWardens() {
        List<Warden> wardens = wardenRepository.findAll();
        if (wardens.isEmpty()) {
            return Collections.emptyList();
        }
        List<Student> projectedStudents;
        if (mongoTemplate != null) {
            Query q = new Query();
            q.fields().include("hostelBlock");
            projectedStudents = mongoTemplate.find(q, Student.class);
        } else {
            projectedStudents = studentRepository.findAll();
        }
        return wardens.stream().map(w -> mapToWardenDto(w, projectedStudents)).collect(Collectors.toList());
    }

    // --- ADMINS ---
    @Override
    public AdminDto createAdmin(AdminDto dto) {
        User user = dto.getUserId() != null ? userRepository.findById(String.valueOf(dto.getUserId())).orElse(null) : null;

        Admin admin = Admin.builder()
                .userId(dto.getUserId())
                .username(dto.getUsername())
                .fullName(dto.getFullName() != null ? dto.getFullName() : (user != null ? user.getFullName() : dto.getUsername()))
                .email(dto.getEmail() != null ? dto.getEmail() : (user != null ? user.getEmail() : null))
                .phone(dto.getPhone() != null ? dto.getPhone() : (user != null ? user.getPhone() : null))
                .department(dto.getDepartment())
                .build();

        return mapToAdminDto(adminRepository.save(admin));
    }

    @Override
    public AdminDto updateAdmin(String id, AdminDto dto) {
        String name = dto.getFullName();
        String email = dto.getEmail();
        String phone = dto.getPhone();
        String dept = dto.getDepartment();

        // Update User entity (Oracle / JPA users table)
        User adminUser = userRepository.findAll().stream()
                .filter(u -> u.getRoles() != null && u.getRoles().stream().anyMatch(r -> "ADMIN".equalsIgnoreCase(r.getName()) || "ROLE_ADMIN".equalsIgnoreCase(r.getName())))
                .findFirst()
                .orElseGet(() -> userRepository.findByUsername("admin").orElse(null));

        if (adminUser != null) {
            if (name != null && !name.isBlank()) adminUser.setFullName(name);
            if (email != null && !email.isBlank()) adminUser.setEmail(email);
            if (phone != null && !phone.isBlank()) adminUser.setPhone(phone);
            userRepository.save(adminUser);
        }

        Admin admin = adminRepository.findAll().stream().findFirst().orElse(null);
        if (admin == null) {
            admin = Admin.builder()
                    .fullName(name != null ? name : "Shanavaaz A")
                    .email(email != null ? email : "admin@kce.ac.in")
                    .phone(phone != null ? phone : "9876543934")
                    .department(dept != null ? dept : "Hostel Administration")
                    .build();
        } else {
            if (name != null && !name.isBlank()) admin.setFullName(name);
            if (email != null && !email.isBlank()) admin.setEmail(email);
            if (phone != null && !phone.isBlank()) admin.setPhone(phone);
            if (dept != null && !dept.isBlank()) admin.setDepartment(dept);
        }
        return mapToAdminDto(adminRepository.save(admin));
    }

    @Override
    public AdminDto getAdminById(Long id) {
        return adminRepository.findById(String.valueOf(id)).map(this::mapToAdminDto)
                .orElseThrow(() -> new ResourceNotFoundException("Admin not found with id: " + id));
    }

    @Override
    public List<AdminDto> getAllAdmins() {
        return adminRepository.findAll().stream().map(this::mapToAdminDto).collect(Collectors.toList());
    }

    // --- ROOMS & ALLOCATIONS ---
    @Override
    public RoomDto createRoom(RoomDto dto) {
        Room room = Room.builder()
                .roomNumber(dto.getRoomNumber())
                .hostelBlock(dto.getHostelBlock())
                .capacity(dto.getCapacity())
                .occupiedBeds(dto.getOccupiedBeds() != null ? dto.getOccupiedBeds() : 0)
                .status(dto.getStatus() != null ? dto.getStatus() : "AVAILABLE")
                .build();

        Room saved = roomRepository.save(room);
        evictCaches("rooms", "staffDashboard");
        return mapToRoomDto(saved);
    }

    @Override
    public RoomDto updateRoom(Long id, RoomDto dto) {
        Room room = roomRepository.findById(String.valueOf(id))
                .orElseThrow(() -> new ResourceNotFoundException("Room not found with id: " + id));

        if (dto.getCapacity() != null) room.setCapacity(dto.getCapacity());
        if (dto.getOccupiedBeds() != null) room.setOccupiedBeds(dto.getOccupiedBeds());
        if (dto.getStatus() != null) room.setStatus(dto.getStatus());

        Room saved = roomRepository.save(room);
        evictCaches("rooms", "staffDashboard");
        return mapToRoomDto(saved);
    }

    @Override
    public void deleteRoom(Long id) {
        if (!roomRepository.existsById(String.valueOf(id))) {
            throw new ResourceNotFoundException("Room not found with id: " + id);
        }
        roomRepository.deleteById(String.valueOf(id));
        evictCaches("rooms", "staffDashboard");
    }

    @Override
    public RoomDto getRoomById(Long id) {
        return roomRepository.findById(String.valueOf(id)).map(this::mapToRoomDto)
                .orElseThrow(() -> new ResourceNotFoundException("Room not found with id: " + id));
    }

    @Override
    @Cacheable(cacheNames = "rooms", key = "'all'")
    public List<RoomDto> getAllRooms() {
        List<Room> rooms = roomRepository.findAll();
        if (rooms.isEmpty()) {
            return Collections.emptyList();
        }
        List<Student> projectedStudents;
        if (mongoTemplate != null) {
            Query q = new Query();
            q.fields().include("roomNumber").include("status");
            projectedStudents = mongoTemplate.find(q, Student.class);
        } else {
            projectedStudents = studentRepository.findAll();
        }
        Map<String, Integer> occupancyByRoom = new HashMap<>();
        for (Student s : projectedStudents) {
            if (s.getRoomNumber() != null && !s.getRoomNumber().isBlank() && !"INACTIVE".equalsIgnoreCase(s.getStatus())) {
                occupancyByRoom.merge(s.getRoomNumber().trim().toUpperCase(), 1, Integer::sum);
            }
        }
        return rooms.stream().map(r -> mapToRoomDto(r, occupancyByRoom)).collect(Collectors.toList());
    }

    @Override
    public RoomAllocation allocateRoom(Long studentId, Long roomId) {
        Student student = studentRepository.findById(String.valueOf(studentId))
                .orElseThrow(() -> new ResourceNotFoundException("Student not found: " + studentId));
        Room room = roomRepository.findById(String.valueOf(roomId))
                .orElseThrow(() -> new ResourceNotFoundException("Room not found: " + roomId));

        if (room.getOccupiedBeds() >= room.getCapacity()) {
            throw new BadRequestException("Room is full!");
        }

        RoomAllocation allocation = RoomAllocation.builder()
                .studentId(student.getId())
                .roomId(room.getId())
                .allocatedAt(LocalDateTime.now())
                .status("ALLOCATED")
                .build();

        room.setOccupiedBeds(room.getOccupiedBeds() + 1);
        if (room.getOccupiedBeds().equals(room.getCapacity())) {
            room.setStatus("FULL");
        }
        roomRepository.save(room);

        student.setRoomNumber(room.getRoomNumber());
        student.setHostelBlock(room.getHostelBlock());
        studentRepository.save(student);

        return roomAllocationRepository.save(allocation);
    }

    @Override
    public void vacateRoom(Long allocationId) {
        RoomAllocation allocation = roomAllocationRepository.findById(String.valueOf(allocationId))
                .orElseThrow(() -> new ResourceNotFoundException("Allocation not found: " + allocationId));

        allocation.setStatus("VACATED");
        allocation.setVacatedAt(LocalDateTime.now());
        roomAllocationRepository.save(allocation);

        if (allocation.getRoomId() != null) {
            roomRepository.findById(allocation.getRoomId()).ifPresent(room -> {
                if (room.getOccupiedBeds() > 0) {
                    room.setOccupiedBeds(room.getOccupiedBeds() - 1);
                    room.setStatus("AVAILABLE");
                    roomRepository.save(room);
                }
            });
        }
    }

    @Override
    public List<RoomAllocation> getAllAllocations() {
        return roomAllocationRepository.findAll();
    }

    // --- ATTENDANCE ---
    @Override
    public AttendanceDto markAttendance(AttendanceDto dto) {
        String studentIdStr = dto.getStudentId() != null ? String.valueOf(dto.getStudentId()) : null;
        LocalDate date = dto.getAttendanceDate() != null ? dto.getAttendanceDate() : LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"));

        Attendance existing = null;
        if (studentIdStr != null) {
            List<Attendance> found = attendanceRepository.findByStudentIdAndAttendanceDate(studentIdStr, date);
            if (found != null && !found.isEmpty()) {
                existing = found.get(0);
                if (found.size() > 1) {
                    for (int i = 1; i < found.size(); i++) {
                        try { attendanceRepository.delete(found.get(i)); } catch (Exception e) { log.warn("Failed to delete duplicate attendance document", e); }
                    }
                }
            }
        }

        if (existing == null) {
            List<Attendance> dateRecords = attendanceRepository.findByAttendanceDate(date);
            List<Attendance> matchingList = dateRecords.stream()
                    .filter(a -> (studentIdStr != null && studentIdStr.equals(a.getStudentId())) ||
                             (dto.getRollNumber() != null && dto.getRollNumber().equalsIgnoreCase(a.getRollNumber())) ||
                             (dto.getStudentName() != null && dto.getStudentName().equalsIgnoreCase(a.getStudentName())))
                    .collect(Collectors.toList());

            if (!matchingList.isEmpty()) {
                existing = matchingList.get(0);
                if (matchingList.size() > 1) {
                    for (int i = 1; i < matchingList.size(); i++) {
                        try { attendanceRepository.delete(matchingList.get(i)); } catch (Exception e) { log.warn("Failed to delete duplicate attendance document", e); }
                    }
                }
            }
        }

        if (existing != null) {
            existing.setStatus(dto.getStatus());
            if (dto.getRemarks() != null) existing.setRemarks(dto.getRemarks());
            if (dto.getStudentName() != null) existing.setStudentName(dto.getStudentName());
            if (dto.getRoomNumber() != null) existing.setRoomNumber(dto.getRoomNumber());
            if (dto.getRollNumber() != null) existing.setRollNumber(dto.getRollNumber());
            AttendanceDto updated = mapToAttendanceDto(attendanceRepository.save(existing));
            evictCaches("staffDashboard", "studentDashboard");
            log.info("Updated existing attendance document for {} on {}: status={}", existing.getStudentName(), date, dto.getStatus());
            return updated;
        }

        Student student = studentIdStr != null ? studentRepository.findById(studentIdStr).orElse(null) : null;

        Attendance attendance = Attendance.builder()
                .studentId(studentIdStr != null ? studentIdStr : (student != null ? String.valueOf(student.getId()) : "1"))
                .studentName(student != null ? student.getFullName() : dto.getStudentName())
                .rollNumber(student != null ? student.getRollNumber() : dto.getRollNumber())
                .roomNumber(student != null ? student.getRoomNumber() : dto.getRoomNumber())
                .attendanceDate(date)
                .status(dto.getStatus())
                .remarks(dto.getRemarks())
                .build();

        AttendanceDto created = mapToAttendanceDto(attendanceRepository.save(attendance));
        evictCaches("staffDashboard", "studentDashboard");
        log.info("Created new attendance document for {} on {}: status={}", attendance.getStudentName(), date, dto.getStatus());
        return created;
    }

    @Override
    public List<AttendanceDto> getAttendanceByDate(LocalDate date) {
        Map<String, Attendance> map = new LinkedHashMap<>();
        for (Attendance a : attendanceRepository.findByAttendanceDate(date)) {
            String key = a.getStudentId() != null ? a.getStudentId() : (a.getRollNumber() != null ? a.getRollNumber() : a.getId());
            map.put(key, a);
        }
        return map.values().stream().map(this::mapToAttendanceDto).collect(Collectors.toList());
    }

    @Override
    public List<AttendanceDto> getAttendanceByDateForStudent(String username, LocalDate date) {
        StudentIdentity identity = resolveStudentIdentity(username);
        if (identity.ownedIds().isEmpty()) {
            return Collections.emptyList();
        }
        return attendanceRepository.findByStudentIdInAndAttendanceDate(identity.ownedIds(), date)
                .stream()
                .map(this::mapToAttendanceDto)
                .collect(Collectors.toList());
    }

    @Override
    public List<AttendanceDto> getAttendanceForAuthenticatedStudent(String username) {
        StudentIdentity identity = resolveStudentIdentity(username);
        if (identity.ownedIds().isEmpty()) {
            return Collections.emptyList();
        }
        List<Attendance> matched = attendanceRepository.findByStudentIdIn(identity.ownedIds());
        if (matched.isEmpty()) {
            return Collections.emptyList();
        }
        Map<LocalDate, Attendance> deduplicatedMap = new LinkedHashMap<>();
        for (Attendance a : matched) {
            LocalDate d = a.getAttendanceDate() != null ? a.getAttendanceDate() : LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"));
            deduplicatedMap.put(d, a);
        }
        return deduplicatedMap.values().stream()
                .sorted((a, b) -> {
                    if (a.getAttendanceDate() == null || b.getAttendanceDate() == null) return 0;
                    return b.getAttendanceDate().compareTo(a.getAttendanceDate());
                })
                .map(this::mapToAttendanceDto)
                .collect(Collectors.toList());
    }

    @Override
    public List<AttendanceDto> getAttendanceByStudentId(String studentId) {
        Set<String> ids = resolveIdsForStudentIdentifier(studentId);
        if (ids.isEmpty()) {
            return Collections.emptyList();
        }
        List<Attendance> matched = attendanceRepository.findByStudentIdIn(ids);
        if (matched.isEmpty()) {
            return Collections.emptyList();
        }
        Map<LocalDate, Attendance> deduplicatedMap = new LinkedHashMap<>();
        for (Attendance a : matched) {
            LocalDate d = a.getAttendanceDate() != null ? a.getAttendanceDate() : LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"));
            deduplicatedMap.put(d, a);
        }
        return deduplicatedMap.values().stream().map(this::mapToAttendanceDto).collect(Collectors.toList());
    }

    @Override
    public List<AttendanceDto> getAttendanceByStudent(Long studentId) {
        if (studentId == null) {
            return Collections.emptyList();
        }
        return getAttendanceByStudentId(String.valueOf(studentId));
    }

    @Override
    public List<AttendanceDto> getAttendanceByMonthForStudent(String username, int year, int month) {
        StudentIdentity identity = resolveStudentIdentity(username);
        if (identity.ownedIds().isEmpty()) {
            return Collections.emptyList();
        }
        LocalDate startDate = LocalDate.of(year, month, 1);
        LocalDate endDate = startDate.plusMonths(1).minusDays(1);
        return attendanceRepository.findByStudentIdInAndAttendanceDateBetween(identity.ownedIds(), startDate, endDate)
                .stream().map(this::mapToAttendanceDto).collect(Collectors.toList());
    }

    @Override
    public List<AttendanceDto> getAttendanceByMonth(Long studentId, int year, int month) {
        if (studentId == null) {
            return Collections.emptyList();
        }
        Set<String> ids = resolveIdsForStudentIdentifier(String.valueOf(studentId));
        LocalDate startDate = LocalDate.of(year, month, 1);
        LocalDate endDate = startDate.plusMonths(1).minusDays(1);
        return attendanceRepository.findByStudentIdInAndAttendanceDateBetween(ids, startDate, endDate)
                .stream().map(this::mapToAttendanceDto).collect(Collectors.toList());
    }

    @Override
    public List<AttendanceDto> markBulkAttendance(List<AttendanceDto> dtoList) {
        return dtoList.stream().map(this::markAttendance).collect(Collectors.toList());
    }

    @Override
    public List<AttendanceDto> getAllAttendance() {
        Map<String, Attendance> map = new LinkedHashMap<>();
        for (Attendance a : attendanceRepository.findAll()) {
            String key = (a.getStudentId() != null ? a.getStudentId() : (a.getRollNumber() != null ? a.getRollNumber() : a.getId())) + "_" + a.getAttendanceDate();
            map.put(key, a);
        }
        return map.values().stream().map(this::mapToAttendanceDto).collect(Collectors.toList());
    }

    // --- COMPLAINTS ---
    @Override
    public ComplaintDto createComplaint(ComplaintDto dto) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        String canonicalStudentId = dto.getStudentId() != null ? String.valueOf(dto.getStudentId()) : null;
        String studentName = dto.getStudentName();
        String roomNumber = dto.getRoomNumber();

        if (auth != null && auth.isAuthenticated() && auth.getName() != null && !auth.getName().isBlank()) {
            StudentIdentity identity = resolveStudentIdentity(auth.getName());
            if (isStudentOnly(auth) || canonicalStudentId == null || canonicalStudentId.isBlank()) {
                canonicalStudentId = identity.canonicalStudentId();
            }
            if (isStudentOnly(auth) || studentName == null || studentName.isBlank() || "Student".equalsIgnoreCase(studentName)) {
                studentName = identity.fullName();
            }
            if (isStudentOnly(auth) || roomNumber == null || roomNumber.isBlank() || "Unassigned".equalsIgnoreCase(roomNumber)) {
                roomNumber = identity.roomNumber();
            }
        }

        if (studentName == null || studentName.isBlank()) studentName = "Student";
        if (roomNumber == null || roomNumber.isBlank()) roomNumber = "Unassigned";

        Complaint complaint = Complaint.builder()
                .studentId(canonicalStudentId)
                .studentName(studentName)
                .roomNumber(roomNumber)
                .category(dto.getCategory() != null ? dto.getCategory() : "Maintenance")
                .title(dto.getTitle() != null ? dto.getTitle() : "Complaint")
                .description(dto.getDescription())
                .status("PENDING")
                .priority(dto.getPriority() != null ? dto.getPriority() : "MEDIUM")
                .createdAt(LocalDateTime.now())
                .build();

        ComplaintDto saved = mapToComplaintDto(complaintRepository.save(complaint));
        evictCaches("staffDashboard", "studentDashboard");
        return saved;
    }

    @Override
    public ComplaintDto updateComplaintStatus(String complaintId, String status) {
        Complaint complaint = complaintRepository.findById(complaintId)
                .orElseGet(() -> complaintRepository.findAll().stream()
                        .filter(c -> c.getId() != null && (c.getId().equals(complaintId) || c.getId().replaceAll("\\D+", "").equals(complaintId.replaceAll("\\D+", ""))))
                        .findFirst()
                        .orElseThrow(() -> new ResourceNotFoundException("Complaint not found: " + complaintId)));

        complaint.setStatus(status != null ? status.toUpperCase() : "OPEN");
        complaint.setUpdatedAt(LocalDateTime.now());
        ComplaintDto saved = mapToComplaintDto(complaintRepository.save(complaint));
        evictCaches("staffDashboard", "studentDashboard");
        return saved;
    }

    @Override
    public ComplaintDto submitComplaintFeedback(String complaintId, Integer rating, String comment) {
        Complaint complaint = complaintRepository.findById(complaintId)
                .orElseGet(() -> complaintRepository.findAll().stream()
                        .filter(c -> c.getId() != null && (c.getId().equals(complaintId) || c.getId().replaceAll("\\D+", "").equals(complaintId.replaceAll("\\D+", ""))))
                        .findFirst()
                        .orElseThrow(() -> new ResourceNotFoundException("Complaint not found: " + complaintId)));

        Feedback feedback = Feedback.builder()
                .complaintId(complaint.getId())
                .studentId(complaint.getStudentId())
                .comments(comment)
                .rating(rating)
                .createdAt(LocalDateTime.now())
                .build();
        feedbackRepository.save(feedback);

        complaint.setRating(rating);
        complaint.setFeedbackComment(comment);
        return mapToComplaintDto(complaintRepository.save(complaint));
    }

    @Override
    public ComplaintDto getComplaintById(String complaintId) {
        Complaint complaint = complaintRepository.findById(complaintId)
                .orElseGet(() -> complaintRepository.findAll().stream()
                        .filter(c -> c.getId() != null && (c.getId().equals(complaintId) || c.getId().replaceAll("\\D+", "").equals(complaintId.replaceAll("\\D+", ""))))
                        .findFirst()
                        .orElseThrow(() -> new ResourceNotFoundException("Complaint not found: " + complaintId)));
        return mapToComplaintDto(complaint);
    }

    @Override
    public List<ComplaintDto> getComplaintsByStudentId(String studentId) {
        Set<String> ids = resolveIdsForStudentIdentifier(studentId);
        if (ids.isEmpty()) {
            return Collections.emptyList();
        }
        return complaintRepository.findByStudentIdIn(ids).stream()
                .map(this::mapToComplaintDto)
                .collect(Collectors.toList());
    }

    @Override
    public List<ComplaintDto> getComplaintsByStudent(Long studentId) {
        if (studentId == null) {
            return Collections.emptyList();
        }
        return getComplaintsByStudentId(String.valueOf(studentId));
    }

    @Override
    public List<ComplaintDto> getComplaintsForAuthenticatedStudent(String username) {
        StudentIdentity identity = resolveStudentIdentity(username);
        if (identity.ownedIds().isEmpty()) {
            return Collections.emptyList();
        }
        return complaintRepository.findByStudentIdIn(identity.ownedIds()).stream()
                .map(this::mapToComplaintDto)
                .collect(Collectors.toList());
    }

    @Override
    public List<ComplaintDto> getAllComplaints() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (isStudentOnly(auth)) {
            return getComplaintsForAuthenticatedStudent(auth.getName());
        }
        List<Complaint> list = mongoTemplate != null
                ? mongoTemplate.find(new Query().with(Sort.by(Sort.Direction.DESC, "createdAt")), Complaint.class)
                : complaintRepository.findAll();
        return list.stream().map(this::mapToComplaintDto).collect(Collectors.toList());
    }

    @Override
    public List<ComplaintDto> getAllComplaints(Integer page, Integer size) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (isStudentOnly(auth)) {
            return getComplaintsForAuthenticatedStudent(auth.getName());
        }
        if (page != null && size != null && page >= 0 && size > 0) {
            return complaintRepository.findAllByOrderByCreatedAtDesc(PageRequest.of(page, Math.min(size, 200)))
                    .stream().map(this::mapToComplaintDto).collect(Collectors.toList());
        }
        return getAllComplaints();
    }

    // --- FEEDBACK ---
    @Override
    public Feedback createFeedback(Feedback feedback) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.isAuthenticated() && isStudentOnly(auth)) {
            StudentIdentity identity = resolveStudentIdentity(auth.getName());
            feedback.setStudentId(identity.canonicalStudentId());
        }
        if (feedback.getCreatedAt() == null) {
            feedback.setCreatedAt(LocalDateTime.now());
        }
        return feedbackRepository.save(feedback);
    }

    @Override
    public List<Feedback> getAllFeedbacks() {
        return feedbackRepository.findAll();
    }

    @Override
    public Feedback getFeedbackById(Long id) {
        return getFeedbackById(String.valueOf(id));
    }

    @Override
    public Feedback getFeedbackById(String id) {
        return feedbackRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Feedback not found: " + id));
    }

    @Override
    public List<Feedback> getFeedbacksByStudentId(String studentId) {
        Set<String> ids = resolveIdsForStudentIdentifier(studentId);
        if (ids.isEmpty()) {
            return Collections.emptyList();
        }
        return feedbackRepository.findByStudentIdIn(ids);
    }

    @Override
    public List<Feedback> getFeedbacksByStudent(Long studentId) {
        if (studentId == null) {
            return Collections.emptyList();
        }
        return getFeedbacksByStudentId(String.valueOf(studentId));
    }

    @Override
    public List<Feedback> getFeedbacksForAuthenticatedStudent(String username) {
        StudentIdentity identity = resolveStudentIdentity(username);
        if (identity.ownedIds().isEmpty()) {
            return Collections.emptyList();
        }
        return feedbackRepository.findByStudentIdIn(identity.ownedIds());
    }

    // --- VISITORS ---
    @Override
    public Visitor registerVisitor(Visitor visitor) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.isAuthenticated() && auth.getName() != null && !auth.getName().isBlank()) {
            StudentIdentity identity = resolveStudentIdentity(auth.getName());
            if (isStudentOnly(auth)) {
                // Never allow a student to register a visitor for another student
                visitor.setStudentId(identity.canonicalStudentId());
                visitor.setStudentName(identity.fullName());
                if (visitor.getRoomNumber() == null || visitor.getRoomNumber().isBlank() || "Unassigned".equalsIgnoreCase(visitor.getRoomNumber())) {
                    visitor.setRoomNumber(identity.roomNumber());
                }
                visitor.setStatus("PENDING");
            } else {
                if (visitor.getStudentId() == null || visitor.getStudentId().isBlank()) {
                    visitor.setStudentId(identity.canonicalStudentId());
                }
                if (visitor.getStudentName() == null || visitor.getStudentName().isBlank()) {
                    visitor.setStudentName(identity.fullName());
                }
            }
        }
        if (visitor.getStatus() == null || visitor.getStatus().isBlank()) {
            visitor.setStatus("PENDING");
        }
        if (visitor.getRiskLevel() == null || visitor.getRiskLevel().isBlank()) {
            visitor.setRiskLevel("LOW");
        }
        if (visitor.getInTime() == null) {
            visitor.setInTime(LocalDateTime.now());
        }

        Visitor saved = visitorRepository.save(visitor);
        evictCaches("staffDashboard", "studentDashboard", "notifications");

        // Auto-create Warden Notification asynchronously so student submit responds immediately
        CompletableFuture.runAsync(() -> {
            try {
                notificationRepository.save(Notification.builder()
                        .title("New Visitor Pass Request")
                        .message(saved.getStudentName() + " requested visitor pass for " + saved.getVisitorName() + " (" + (saved.getRelationship() != null ? saved.getRelationship() : "Parent") + ")")
                        .type("info")
                        .forRole("warden")
                        .read(false)
                        .createdAt(LocalDateTime.now())
                        .build());
            } catch (Exception e) {
                log.warn("Failed to create warden notification for visitor pass: {}", e.getMessage());
            }
        });

        return saved;
    }

    @Override
    public VisitorLog logVisitorEntry(VisitorLog visitorLog) {
        String safeId = visitorLog.getId() != null ? visitorLog.getId() : visitorLog.getVisitorId();
        String targetVName = visitorLog.getVisitorName() != null ? visitorLog.getVisitorName().trim() : "";
        String targetSName = visitorLog.getStudentName() != null ? visitorLog.getStudentName().trim() : "";
        String newStatus = visitorLog.getStatus() != null && !visitorLog.getStatus().isBlank() ? visitorLog.getStatus() : "APPROVED";

        Visitor targetVisitor = null;

        if (safeId != null && !safeId.isBlank()) {
            targetVisitor = visitorRepository.findById(safeId).orElse(null);
            if (targetVisitor == null) {
                targetVisitor = visitorRepository.findAll().stream()
                        .filter(v -> safeId.equalsIgnoreCase(v.getId()))
                        .findFirst().orElse(null);
            }
        }

        if (targetVisitor != null) {
            targetVisitor.setStatus(newStatus);
            if (visitorLog.getRiskLevel() != null && !visitorLog.getRiskLevel().isBlank()) {
                targetVisitor.setRiskLevel(visitorLog.getRiskLevel());
            }
            Visitor updated = visitorRepository.save(targetVisitor);

            return VisitorLog.builder()
                    .id(updated.getId())
                    .visitorId(updated.getId())
                    .visitorName(updated.getVisitorName())
                    .studentName(updated.getStudentName())
                    .roomNumber(updated.getRoomNumber())
                    .relation(updated.getRelationship() != null ? updated.getRelationship() : "Parent")
                    .phone(updated.getPhone() != null ? updated.getPhone() : "")
                    .purpose(updated.getPurpose() != null ? updated.getPurpose() : "Visit")
                    .checkInTime(updated.getInTime() != null ? updated.getInTime().toLocalTime().toString() : "—")
                    .checkOutTime(updated.getOutTime() != null ? updated.getOutTime().toLocalTime().toString() : "—")
                    .logDate(updated.getInTime() != null ? updated.getInTime().toLocalDate() : LocalDate.now())
                    .status(updated.getStatus())
                    .riskLevel(updated.getRiskLevel() != null ? updated.getRiskLevel() : "LOW")
                    .idVerified(updated.getIdVerified() != null ? updated.getIdVerified() : false)
                    .build();
        }

        return VisitorLog.builder()
                .id(safeId != null ? safeId : "V1")
                .visitorId(safeId != null ? safeId : "V1")
                .visitorName(targetVName)
                .studentName(targetSName)
                .status(newStatus)
                .build();
    }

    @Override
    public VisitorLog checkOutVisitor(String logId) {
        String safeId = logId != null ? logId : "";
        Visitor v = visitorRepository.findById(safeId)
                .orElseGet(() -> visitorRepository.findAll().stream()
                        .filter(vis -> safeId.equalsIgnoreCase(vis.getId()))
                        .findFirst()
                        .orElse(null));
        if (v != null) {
            v.setStatus("CHECKED_OUT");
            v.setOutTime(LocalDateTime.now());
            Visitor updated = visitorRepository.save(v);
            return VisitorLog.builder()
                    .id(updated.getId())
                    .visitorId(updated.getId())
                    .visitorName(updated.getVisitorName())
                    .studentName(updated.getStudentName())
                    .status(updated.getStatus())
                    .checkOutTime(LocalDateTime.now().toLocalTime().toString())
                    .build();
        }
        return VisitorLog.builder().id(safeId).status("CHECKED_OUT").build();
    }

    private List<VisitorLog> mapVisitorsToLogs(List<Visitor> registeredVisitors) {
        if (registeredVisitors == null || registeredVisitors.isEmpty()) {
            return Collections.emptyList();
        }

        Set<String> missingRoomStudentIds = new LinkedHashSet<>();
        for (Visitor v : registeredVisitors) {
            if (v != null && (v.getRoomNumber() == null || v.getRoomNumber().isBlank() || "Unassigned".equalsIgnoreCase(v.getRoomNumber()))
                    && v.getStudentId() != null && !v.getStudentId().isBlank()) {
                missingRoomStudentIds.add(v.getStudentId());
            }
        }

        Map<String, String> roomByStudentId = new HashMap<>();
        if (!missingRoomStudentIds.isEmpty()) {
            for (Student st : studentRepository.findAllById(missingRoomStudentIds)) {
                if (st != null && st.getId() != null && st.getRoomNumber() != null && !st.getRoomNumber().isBlank()) {
                    roomByStudentId.put(st.getId(), st.getRoomNumber());
                }
            }
        }

        Map<String, VisitorLog> mergedMap = new LinkedHashMap<>();
        for (Visitor v : registeredVisitors) {
            if (v == null || v.getId() == null) continue;

            String vRoom = v.getRoomNumber();
            if (vRoom == null || vRoom.isBlank() || vRoom.equalsIgnoreCase("Unassigned")) {
                vRoom = (v.getStudentId() != null && roomByStudentId.containsKey(v.getStudentId()))
                        ? roomByStudentId.get(v.getStudentId())
                        : "Unassigned";
            }

            VisitorLog logEntry = VisitorLog.builder()
                    .id(v.getId())
                    .visitorId(v.getId())
                    .visitorName(v.getVisitorName() != null ? v.getVisitorName() : "Visitor")
                    .studentId(v.getStudentId())
                    .studentName(v.getStudentName() != null ? v.getStudentName() : "Student")
                    .roomNumber(vRoom)
                    .relation(v.getRelationship() != null ? v.getRelationship() : "Parent")
                    .phone(v.getPhone() != null ? v.getPhone() : "")
                    .purpose(v.getPurpose() != null ? v.getPurpose() : "Visit")
                    .checkInTime(v.getInTime() != null ? v.getInTime().toLocalTime().toString() : "—")
                    .checkOutTime(v.getOutTime() != null ? v.getOutTime().toLocalTime().toString() : "—")
                    .logDate(v.getInTime() != null ? v.getInTime().toLocalDate() : LocalDate.now())
                    .status(v.getStatus() != null ? v.getStatus() : "PENDING")
                    .riskLevel(v.getRiskLevel() != null ? v.getRiskLevel() : "LOW")
                    .idVerified(v.getIdVerified() != null ? v.getIdVerified() : false)
                    .build();
            mergedMap.put(v.getId(), logEntry);
        }
        return new ArrayList<>(mergedMap.values());
    }

    @Override
    public List<VisitorLog> getVisitorLogs() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (isStudentOnly(auth)) {
            return getVisitorLogsForAuthenticatedStudent(auth.getName());
        }
        try {
            return mapVisitorsToLogs(visitorRepository.findAll());
        } catch (Exception e) {
            log.warn("Failed to fetch registered visitors from repository: {}", e.getMessage());
            return Collections.emptyList();
        }
    }

    @Override
    public List<VisitorLog> getVisitorLogsForAuthenticatedStudent(String username) {
        StudentIdentity identity = resolveStudentIdentity(username);
        if (identity.ownedIds().isEmpty()) {
            return Collections.emptyList();
        }
        try {
            return mapVisitorsToLogs(visitorRepository.findByStudentIdIn(identity.ownedIds()));
        } catch (Exception e) {
            log.warn("Failed to fetch student visitors from repository: {}", e.getMessage());
            return Collections.emptyList();
        }
    }

    @Override
    public List<VisitorLog> getVisitorLogsByStudent(String studentId) {
        Set<String> ids = resolveIdsForStudentIdentifier(studentId);
        if (ids.isEmpty()) {
            return Collections.emptyList();
        }
        try {
            return mapVisitorsToLogs(visitorRepository.findByStudentIdIn(ids));
        } catch (Exception e) {
            log.warn("Failed to fetch student visitors by ID: {}", e.getMessage());
            return Collections.emptyList();
        }
    }

    // --- LEAVE REQUESTS ---
    @Override
    public LeaveRequestDto applyLeave(LeaveRequestDto dto) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();

        String canonicalId = dto.getStudentId() != null ? String.valueOf(dto.getStudentId()) : null;
        String name = dto.getStudentName();
        String room = dto.getRoomNumber();

        if (auth != null && auth.isAuthenticated() && auth.getName() != null && !auth.getName().isBlank()) {
            StudentIdentity identity = resolveStudentIdentity(auth.getName());
            if (isStudentOnly(auth) || canonicalId == null || canonicalId.isBlank()) {
                canonicalId = identity.canonicalStudentId();
            }
            if (isStudentOnly(auth) || name == null || name.isBlank() || "Student".equalsIgnoreCase(name)) {
                name = identity.fullName();
            }
            if (isStudentOnly(auth) || room == null || room.isBlank() || "Unassigned".equalsIgnoreCase(room)) {
                room = identity.roomNumber();
            }
        }

        if (name == null || name.isBlank()) name = "Student";
        if (room == null || room.isBlank()) room = "Unassigned";

        LeaveRequest leaveRequest = LeaveRequest.builder()
                .studentId(canonicalId)
                .studentName(name)
                .roomNumber(room)
                .startDate(dto.getStartDate())
                .endDate(dto.getEndDate())
                .reason(dto.getReason())
                .status("PENDING")
                .createdAt(LocalDateTime.now())
                .build();

        LeaveRequestDto saved = mapToLeaveRequestDto(leaveRequestRepository.save(leaveRequest));
        evictCaches("staffDashboard", "studentDashboard");
        return saved;
    }

    @Override
    public LeaveRequestDto updateLeaveStatus(String leaveId, String status, String remarks) {
        LeaveRequest leaveRequest = leaveRequestRepository.findById(leaveId)
                .orElseGet(() -> leaveRequestRepository.findAll().stream()
                        .filter(l -> l.getId() != null && (l.getId().equals(leaveId) || l.getId().replaceAll("\\D+", "").equals(leaveId.replaceAll("\\D+", ""))))
                        .findFirst()
                        .orElseThrow(() -> new ResourceNotFoundException("Leave request not found: " + leaveId)));

        leaveRequest.setStatus(status != null ? status.toUpperCase() : "PENDING");
        leaveRequest.setWardenRemarks(remarks);
        leaveRequest.setReviewedAt(LocalDateTime.now());
        LeaveRequestDto saved = mapToLeaveRequestDto(leaveRequestRepository.save(leaveRequest));
        evictCaches("staffDashboard", "studentDashboard");
        return saved;
    }

    @Override
    public LeaveRequestDto getLeaveRequestById(String leaveId) {
        LeaveRequest leaveRequest = leaveRequestRepository.findById(leaveId)
                .orElseThrow(() -> new ResourceNotFoundException("Leave request not found: " + leaveId));
        return mapToLeaveRequestDto(leaveRequest);
    }

    @Override
    public List<LeaveRequestDto> getLeaveRequestsByStudentId(String studentId) {
        Set<String> ids = resolveIdsForStudentIdentifier(studentId);
        if (ids.isEmpty()) {
            return Collections.emptyList();
        }
        return leaveRequestRepository.findByStudentIdIn(ids).stream()
                .map(this::mapToLeaveRequestDto)
                .collect(Collectors.toList());
    }

    @Override
    public List<LeaveRequestDto> getLeaveRequestsByStudent(Long studentId) {
        if (studentId == null) {
            return Collections.emptyList();
        }
        return getLeaveRequestsByStudentId(String.valueOf(studentId));
    }

    @Override
    public List<LeaveRequestDto> getLeaveRequestsForAuthenticatedStudent(String username) {
        StudentIdentity identity = resolveStudentIdentity(username);
        if (identity.ownedIds().isEmpty()) {
            return Collections.emptyList();
        }
        return leaveRequestRepository.findByStudentIdIn(identity.ownedIds()).stream()
                .map(this::mapToLeaveRequestDto)
                .collect(Collectors.toList());
    }

    @Override
    public List<LeaveRequestDto> getAllLeaveRequests() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (isStudentOnly(auth)) {
            return getLeaveRequestsForAuthenticatedStudent(auth.getName());
        }
        List<LeaveRequest> list = mongoTemplate != null
                ? mongoTemplate.find(new Query().with(Sort.by(Sort.Direction.DESC, "createdAt")), LeaveRequest.class)
                : leaveRequestRepository.findAll();
        return list.stream()
                .map(this::mapToLeaveRequestDto)
                .collect(Collectors.toList());
    }

    @Override
    public List<LeaveRequestDto> getAllLeaveRequests(Integer page, Integer size) {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (isStudentOnly(auth)) {
            return getLeaveRequestsForAuthenticatedStudent(auth.getName());
        }
        if (page != null && size != null && page >= 0 && size > 0) {
            return leaveRequestRepository.findAllByOrderByCreatedAtDesc(PageRequest.of(page, Math.min(size, 200)))
                    .stream().map(this::mapToLeaveRequestDto).collect(Collectors.toList());
        }
        return getAllLeaveRequests();
    }

    // --- MESS MANAGEMENT ---
    @Override
    public MessMenu createOrUpdateMessMenu(MessMenu messMenu) {
        if (messMenu.getDayOfWeek() == null || messMenu.getDayOfWeek().isBlank()) {
            throw new BadRequestException("dayOfWeek is required");
        }
        String rawDay = messMenu.getDayOfWeek().trim();
        List<String> validDays = List.of("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday");
        String targetDay = validDays.stream()
                .filter(d -> d.equalsIgnoreCase(rawDay))
                .findFirst()
                .orElse(rawDay.substring(0, 1).toUpperCase() + rawDay.substring(1).toLowerCase());

        messMenu.setDayOfWeek(targetDay);

        List<MessMenu> existingList = messMenuRepository.findAll().stream()
                .filter(m -> m.getDayOfWeek() != null && m.getDayOfWeek().equalsIgnoreCase(targetDay))
                .collect(Collectors.toList());

        if (!existingList.isEmpty()) {
            MessMenu existing = existingList.get(0);
            existing.setDayOfWeek(targetDay);
            existing.setBreakfast(messMenu.getBreakfast());
            existing.setLunch(messMenu.getLunch());
            existing.setSnacks(messMenu.getSnacks());
            existing.setDinner(messMenu.getDinner());
            existing.setSpecialItem(messMenu.getSpecialItem());
            existing.setNotes(messMenu.getNotes());

            if (existingList.size() > 1) {
                for (int i = 1; i < existingList.size(); i++) {
                    try { messMenuRepository.delete(existingList.get(i)); } catch (Exception e) { log.warn("Failed to delete duplicate MessMenu", e); }
                }
            }
            MessMenu saved = messMenuRepository.save(existing);
            evictCaches("messMenus");
            return saved;
        }

        MessMenu saved = messMenuRepository.save(messMenu);
        evictCaches("messMenus");
        return saved;
    }

    @Override
    public MessMenu getMessMenuByDay(String dayOfWeek) {
        return messMenuRepository.findByDayOfWeekIgnoreCase(dayOfWeek)
                .orElse(null);
    }

    @Override
    @Cacheable(cacheNames = "messMenus", key = "'all'")
    public List<MessMenu> getAllMessMenus() {
        List<MessMenu> all = messMenuRepository.findAll();
        List<String> days = List.of("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday");

        Map<String, MessMenu> dayMap = new LinkedHashMap<>();
        for (MessMenu m : all) {
            if (m.getDayOfWeek() != null) {
                String raw = m.getDayOfWeek().trim();
                String normalizedDay = days.stream().filter(d -> d.equalsIgnoreCase(raw)).findFirst().orElse(raw);
                if (!dayMap.containsKey(normalizedDay)) {
                    m.setDayOfWeek(normalizedDay);
                    dayMap.put(normalizedDay, m);
                } else {
                    try { messMenuRepository.delete(m); } catch (Exception e) { log.warn("Deleted duplicate mess menu document", e); }
                }
            }
        }
        return new java.util.ArrayList<>(dayMap.values());
    }

    @Override
    public MessFeedback submitMessFeedback(MessFeedback feedback) {
        String studentId = feedback.getStudentId();
        String studentName = feedback.getStudentName();

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.isAuthenticated() && auth.getName() != null && !auth.getName().isBlank()) {
            StudentIdentity identity = resolveStudentIdentity(auth.getName());
            if (isStudentOnly(auth) || studentId == null || studentId.isBlank()) {
                studentId = identity.canonicalStudentId();
            }
            if (isStudentOnly(auth) || studentName == null || studentName.isBlank() || "Student".equalsIgnoreCase(studentName)) {
                studentName = identity.fullName();
            }
        }

        final String finalStudentId = (studentId == null || studentId.isBlank()) ? "unknown" : studentId;
        final String finalStudentName = (studentName == null || studentName.isBlank()) ? "Student" : studentName;
        final String todayDate = feedback.getDate() != null ? feedback.getDate() : java.time.LocalDate.now().toString();

        MessFeedback existing = messFeedbackRepository.findByStudentIdAndDate(finalStudentId, todayDate)
                .orElse(null);

        if (existing == null) {
            existing = MessFeedback.builder()
                    .studentId(finalStudentId)
                    .studentName(finalStudentName)
                    .date(todayDate)
                    .createdAt(java.time.LocalDateTime.now())
                    .build();
        }

        existing.setStudentId(finalStudentId);
        existing.setStudentName(finalStudentName);
        existing.setUpdatedAt(java.time.LocalDateTime.now());

        if (feedback.getBreakfastRating() != null) existing.setBreakfastRating(feedback.getBreakfastRating());
        if (feedback.getLunchRating() != null) existing.setLunchRating(feedback.getLunchRating());
        if (feedback.getSnacksRating() != null) existing.setSnacksRating(feedback.getSnacksRating());
        if (feedback.getDinnerRating() != null) existing.setDinnerRating(feedback.getDinnerRating());

        if (feedback.getBreakfastComment() != null) existing.setBreakfastComment(feedback.getBreakfastComment());
        if (feedback.getLunchComment() != null) existing.setLunchComment(feedback.getLunchComment());
        if (feedback.getSnacksComment() != null) existing.setSnacksComment(feedback.getSnacksComment());
        if (feedback.getDinnerComment() != null) existing.setDinnerComment(feedback.getDinnerComment());

        // Handle single meal submission format ONLY if bulk fields are not provided
        boolean hasBulkRatings = (feedback.getBreakfastRating() != null || feedback.getLunchRating() != null || feedback.getSnacksRating() != null || feedback.getDinnerRating() != null);
        if (!hasBulkRatings && feedback.getMealType() != null && feedback.getRating() != null) {
            String mType = feedback.getMealType().toUpperCase();
            String c = feedback.getComments() != null ? feedback.getComments() : "";
            int r = feedback.getRating();
            if (mType.contains("BREAKFAST")) {
                existing.setBreakfastRating(r);
                if (!c.isBlank()) existing.setBreakfastComment(c);
            } else if (mType.contains("LUNCH")) {
                existing.setLunchRating(r);
                if (!c.isBlank()) existing.setLunchComment(c);
            } else if (mType.contains("SNACK")) {
                existing.setSnacksRating(r);
                if (!c.isBlank()) existing.setSnacksComment(c);
            } else if (mType.contains("DINNER")) {
                existing.setDinnerRating(r);
                if (!c.isBlank()) existing.setDinnerComment(c);
            }
        }

        // Calculate overall average rating
        double sum = 0.0;
        int count = 0;
        if (existing.getBreakfastRating() != null && existing.getBreakfastRating() > 0) { sum += existing.getBreakfastRating(); count++; }
        if (existing.getLunchRating() != null && existing.getLunchRating() > 0) { sum += existing.getLunchRating(); count++; }
        if (existing.getSnacksRating() != null && existing.getSnacksRating() > 0) { sum += existing.getSnacksRating(); count++; }
        if (existing.getDinnerRating() != null && existing.getDinnerRating() > 0) { sum += existing.getDinnerRating(); count++; }

        if (count > 0) {
            existing.setOverallRating(Math.round((sum / count) * 10.0) / 10.0);
        } else if (feedback.getRating() != null) {
            existing.setOverallRating(Double.valueOf(feedback.getRating()));
        }

        return messFeedbackRepository.save(existing);
    }

    @Override
    public List<MessFeedback> getAllMessFeedback() {
        return messFeedbackRepository.findAll();
    }

    @Override
    public List<MessFeedback> getMessFeedbackForAuthenticatedStudent(String username) {
        StudentIdentity identity = resolveStudentIdentity(username);
        if (identity.ownedIds().isEmpty()) {
            return Collections.emptyList();
        }
        return messFeedbackRepository.findByStudentIdIn(identity.ownedIds());
    }

    @Override
    public FoodWastage recordFoodWastage(FoodWastage wastage) {
        if (wastage.getLogDate() == null) {
            wastage.setLogDate(LocalDate.now());
        }
        double b = wastage.getBreakfastWastage() != null ? wastage.getBreakfastWastage() : 0.0;
        double l = wastage.getLunchWastage() != null ? wastage.getLunchWastage() : 0.0;
        double d = wastage.getDinnerWastage() != null ? wastage.getDinnerWastage() : 0.0;
        if (wastage.getWastageKg() == null || wastage.getWastageKg() == 0.0) {
            wastage.setWastageKg(b + l + d);
        }
        if (wastage.getOverallRating() == null) {
            wastage.setOverallRating(4.5);
        }
        return foodWastageRepository.save(wastage);
    }

    @Override
    public List<FoodWastage> getFoodWastageLogs() {
        return foodWastageRepository.findAll();
    }

    // --- RESOURCES ---
    @Override
    public ResourceItem createResource(ResourceItem resource) {
        return resourceItemRepository.save(resource);
    }

    @Override
    public ResourceItem updateResource(Long id, ResourceItem resource) {
        ResourceItem existing = resourceItemRepository.findById(String.valueOf(id))
                .orElseThrow(() -> new ResourceNotFoundException("Resource not found: " + id));

        if (resource.getName() != null) existing.setName(resource.getName());
        if (resource.getUnit() != null) existing.setUnit(resource.getUnit());
        if (resource.getCurrent() != null) existing.setCurrent(resource.getCurrent());
        if (resource.getThreshold() != null) existing.setThreshold(resource.getThreshold());
        if (resource.getMax() != null) existing.setMax(resource.getMax());
        if (resource.getTrend() != null) existing.setTrend(resource.getTrend());
        if (resource.getAnomaly() != null) existing.setAnomaly(resource.getAnomaly());
        if (resource.getHostelBlock() != null) existing.setHostelBlock(resource.getHostelBlock());
        if (resource.getStatus() != null) existing.setStatus(resource.getStatus());

        return resourceItemRepository.save(existing);
    }

    @Override
    public void deleteResource(Long id) {
        if (!resourceItemRepository.existsById(String.valueOf(id))) {
            throw new ResourceNotFoundException("Resource not found: " + id);
        }
        resourceItemRepository.deleteById(String.valueOf(id));
    }

    @Override
    public List<ResourceItem> getAllResources() {
        return resourceItemRepository.findAll();
    }

    // --- UTILITY MONITORING ---
    @Override
    public UtilityMonitoring recordUtility(UtilityMonitoring utility) {
        if (utility.getReadingDate() == null) {
            utility.setReadingDate(LocalDate.now());
        }
        if (utility.getHostelBlock() == null || utility.getHostelBlock().isBlank()) {
            utility.setHostelBlock("Block D");
        }
        if (utility.getElectricityUsage() == null) utility.setElectricityUsage(0.0);
        if (utility.getWaterUsage() == null) utility.setWaterUsage(0.0);
        if (utility.getInternetUsage() == null) utility.setInternetUsage(0.0);
        if (utility.getGeneratorUsage() == null) utility.setGeneratorUsage(0.0);
        if (utility.getMaintenanceCost() == null) utility.setMaintenanceCost(0.0);
        return utilityMonitoringRepository.save(utility);
    }

    @Override
    public List<UtilityMonitoring> getAllUtilityLogs() {
        return utilityMonitoringRepository.findAll();
    }

    // --- NOTIFICATIONS ---
    @Override
    public Notification createNotification(Notification notification) {
        if (notification.getCreatedAt() == null) {
            notification.setCreatedAt(LocalDateTime.now());
        }
        if (notification.getRead() == null) {
            notification.setRead(false);
        }
        if (notification.getForRole() == null || notification.getForRole().isBlank()) {
            notification.setForRole("all");
        }
        Notification saved = notificationRepository.save(notification);
        evictCaches("notifications");
        return saved;
    }

    @Override
    public List<Notification> getNotificationsForUser(Long userId) {
        return notificationRepository.findByUserIdOrderByCreatedAtDesc(String.valueOf(userId));
    }

    @Override
    @Cacheable(cacheNames = "notifications", key = "'all'")
    public List<Notification> getAllNotifications() {
        List<Notification> sorted = notificationRepository.findAllByOrderByCreatedAtDesc();
        if (sorted != null && !sorted.isEmpty()) {
            return sorted;
        }
        return notificationRepository.findAll().stream()
                .sorted((a, b) -> {
                    if (a.getCreatedAt() == null || b.getCreatedAt() == null) return 0;
                    return b.getCreatedAt().compareTo(a.getCreatedAt());
                })
                .collect(Collectors.toList());
    }

    @Override
    public void markNotificationAsRead(String id) {
        Notification notification = notificationRepository.findById(id)
                .orElseGet(() -> notificationRepository.findAll().stream()
                        .filter(n -> id.equalsIgnoreCase(n.getId()))
                        .findFirst()
                        .orElse(null));
        if (notification != null) {
            notification.setRead(true);
            notificationRepository.save(notification);
            evictCaches("notifications");
        }
    }

    @Override
    public void deleteNotification(String id) {
        if (notificationRepository.existsById(id)) {
            notificationRepository.deleteById(id);
            evictCaches("notifications");
        }
    }

    @Override
    public void deleteAllNotifications() {
        notificationRepository.deleteAll();
        evictCaches("notifications");
    }

    // --- DASHBOARDS ---
    @Override
    @Cacheable(cacheNames = "studentDashboard", key = "#username != null ? #username.trim().toLowerCase() : 'anon'")
    public DashboardMetricsDto getStudentDashboard(String username) {
        long pendingComplaints = 0L;
        long pendingLeaves = 0L;
        long activeVisitors = 0L;
        double todayAttendanceRate = 0.0;

        try {
            StudentIdentity identity = resolveStudentIdentity(username);
            if (!identity.ownedIds().isEmpty()) {
                final Set<String> ownedIds = identity.ownedIds();

                CompletableFuture<Long> complaintsFuture = CompletableFuture.supplyAsync(() ->
                        complaintRepository.findByStudentIdIn(ownedIds).stream()
                                .filter(c -> c.getStatus() != null && !"RESOLVED".equalsIgnoreCase(c.getStatus()))
                                .count());

                CompletableFuture<Long> leavesFuture = CompletableFuture.supplyAsync(() ->
                        leaveRequestRepository.findByStudentIdIn(ownedIds).stream()
                                .filter(l -> l.getStatus() != null && "PENDING".equalsIgnoreCase(l.getStatus()))
                                .count());

                CompletableFuture<Long> visitorsFuture = CompletableFuture.supplyAsync(() ->
                        visitorRepository.findByStudentIdIn(ownedIds).stream()
                                .filter(v -> v.getStatus() != null && ("PENDING".equalsIgnoreCase(v.getStatus())
                                        || "APPROVED".equalsIgnoreCase(v.getStatus())
                                        || "ACTIVE".equalsIgnoreCase(v.getStatus())
                                        || "CHECKED_IN".equalsIgnoreCase(v.getStatus())))
                                .count());

                CompletableFuture<List<Attendance>> attendanceFuture = CompletableFuture.supplyAsync(() ->
                        attendanceRepository.findByStudentIdIn(ownedIds));

                CompletableFuture.allOf(complaintsFuture, leavesFuture, visitorsFuture, attendanceFuture).join();

                pendingComplaints = complaintsFuture.get();
                pendingLeaves = leavesFuture.get();
                activeVisitors = visitorsFuture.get();

                List<Attendance> studentAtt = attendanceFuture.get();
                if (studentAtt != null && !studentAtt.isEmpty()) {
                    Map<LocalDate, Attendance> byDate = new LinkedHashMap<>();
                    for (Attendance a : studentAtt) {
                        LocalDate d = a.getAttendanceDate() != null ? a.getAttendanceDate() : LocalDate.now(java.time.ZoneId.of("Asia/Kolkata"));
                        byDate.put(d, a);
                    }
                    long presentCount = byDate.values().stream()
                            .filter(a -> "PRESENT".equalsIgnoreCase(a.getStatus()))
                            .count();
                    todayAttendanceRate = Math.round(((double) presentCount / byDate.size()) * 100.0);
                }
            }
        } catch (Exception e) {
            log.warn("Could not calculate student specific metrics for username: {}", username, e);
        }

        return DashboardMetricsDto.builder()
                .totalStudents(1L)
                .totalWardens(0L)
                .totalRooms(0L)
                .occupiedRooms(0L)
                .availableBeds(0L)
                .pendingComplaints(pendingComplaints)
                .pendingLeaveRequests(pendingLeaves)
                .activeVisitors(activeVisitors)
                .todayAttendanceRate(todayAttendanceRate)
                .build();
    }

    private DashboardMetricsDto buildStaffDashboardMetrics() {
        CompletableFuture<Long> studentCountFuture = CompletableFuture.supplyAsync(studentRepository::count);
        CompletableFuture<Long> wardenCountFuture = CompletableFuture.supplyAsync(wardenRepository::count);
        CompletableFuture<List<Room>> roomsFuture = CompletableFuture.supplyAsync(() -> {
            if (mongoTemplate != null) {
                Query q = new Query();
                q.fields().include("status").include("capacity").include("occupiedBeds");
                return mongoTemplate.find(q, Room.class);
            }
            return roomRepository.findAll();
        });
        CompletableFuture<Long> complaintsFuture = CompletableFuture.supplyAsync(() -> {
            if (mongoTemplate != null) {
                return mongoTemplate.count(new Query(Criteria.where("status").ne("RESOLVED")), Complaint.class);
            }
            return complaintRepository.findAll().stream()
                    .filter(c -> c.getStatus() != null && !"RESOLVED".equalsIgnoreCase(c.getStatus())).count();
        });
        CompletableFuture<Long> leavesFuture = CompletableFuture.supplyAsync(() -> {
            if (mongoTemplate != null) {
                return mongoTemplate.count(new Query(Criteria.where("status").is("PENDING")), LeaveRequest.class);
            }
            return (long) leaveRequestRepository.findByStatus("PENDING").size();
        });
        CompletableFuture<Long> visitorsFuture = CompletableFuture.supplyAsync(() -> {
            long count = visitorLogRepository.count();
            if (count == 0) {
                if (mongoTemplate != null) {
                    count = mongoTemplate.count(
                            new Query(Criteria.where("status").in("PENDING", "APPROVED", "ACTIVE", "CHECKED_IN", "pending", "approved", "active", "checked_in")),
                            Visitor.class);
                } else {
                    count = visitorRepository.findAll().stream()
                            .filter(v -> v.getStatus() != null && ("PENDING".equalsIgnoreCase(v.getStatus())
                                    || "APPROVED".equalsIgnoreCase(v.getStatus())
                                    || "ACTIVE".equalsIgnoreCase(v.getStatus())
                                    || "CHECKED_IN".equalsIgnoreCase(v.getStatus())))
                            .count();
                }
            }
            return count;
        });
        CompletableFuture<Double> attendanceRateFuture = CompletableFuture.supplyAsync(() -> {
            if (mongoTemplate != null) {
                long total = mongoTemplate.count(new Query(), Attendance.class);
                if (total == 0) return 100.0;
                long present = mongoTemplate.count(new Query(Criteria.where("status").regex("^present$", "i")), Attendance.class);
                return (double) Math.round(((double) present / total) * 100.0);
            }
            List<Attendance> allAtt = attendanceRepository.findAll();
            if (allAtt.isEmpty()) return 100.0;
            long presentCount = allAtt.stream().filter(a -> "PRESENT".equalsIgnoreCase(a.getStatus())).count();
            return (double) Math.round(((double) presentCount / allAtt.size()) * 100.0);
        });

        CompletableFuture.allOf(
                studentCountFuture, wardenCountFuture, roomsFuture,
                complaintsFuture, leavesFuture, visitorsFuture, attendanceRateFuture
        ).join();

        List<Room> allRooms = roomsFuture.join();
        long occupiedRooms = allRooms.stream()
                .filter(r -> "FULL".equalsIgnoreCase(r.getStatus()) || "OCCUPIED".equalsIgnoreCase(r.getStatus()) || (r.getOccupiedBeds() != null && r.getOccupiedBeds() > 0))
                .count();
        long availableBeds = allRooms.stream()
                .mapToLong(r -> {
                    int cap = r.getCapacity() != null ? r.getCapacity() : 2;
                    int occ = r.getOccupiedBeds() != null ? r.getOccupiedBeds() : 0;
                    return Math.max(0, cap - occ);
                }).sum();

        return DashboardMetricsDto.builder()
                .totalStudents(studentCountFuture.join())
                .totalWardens(wardenCountFuture.join())
                .totalRooms((long) allRooms.size())
                .occupiedRooms(occupiedRooms)
                .availableBeds(availableBeds)
                .pendingComplaints(complaintsFuture.join())
                .pendingLeaveRequests(leavesFuture.join())
                .activeVisitors(visitorsFuture.join())
                .todayAttendanceRate(attendanceRateFuture.join())
                .build();
    }

    @Override
    @Cacheable(cacheNames = "staffDashboard", key = "'global'")
    public DashboardMetricsDto getWardenDashboard(String username) {
        return buildStaffDashboardMetrics();
    }

    @Override
    @Cacheable(cacheNames = "staffDashboard", key = "'global'")
    public DashboardMetricsDto getAdminDashboard(String username) {
        return buildStaffDashboardMetrics();
    }

    // --- MAPPER HELPERS ---
    private String resolveHostelBlock(String roomNumber, String currentBlock) {
        if (roomNumber != null && !roomNumber.isBlank()) {
            String trimmed = roomNumber.trim().toUpperCase();
            if (trimmed.startsWith("D-") || trimmed.startsWith("D")) return "Block D";
            if (trimmed.startsWith("A-") || trimmed.startsWith("A")) return "Block A";
            if (trimmed.startsWith("B-") || trimmed.startsWith("B")) return "Block B";
            if (trimmed.startsWith("C-") || trimmed.startsWith("C")) return "Block C";
        }
        return (currentBlock != null && !currentBlock.isBlank()) ? currentBlock : "Block D";
    }

    private StudentDto mapToStudentDto(Student s) {
        Object mappedId = s.getId();
        try {
            if (s.getId() != null && s.getId().matches("\\d+")) {
                mappedId = Long.parseLong(s.getId());
            }
        } catch (Exception e) {}

        String resolvedBlock = resolveHostelBlock(s.getRoomNumber(), s.getHostelBlock());

        return StudentDto.builder()
                .id(mappedId)
                .oracleUserId(s.getOracleUserId())
                .authUserId(s.getAuthUserId())
                .userId(s.getUserId())
                .rollNumber(s.getRollNumber())
                .fullName(s.getFullName())
                .email(s.getEmail())
                .phone(s.getPhone())
                .department(s.getDepartment())
                .yearOfStudy(s.getYearOfStudy())
                .hostelBlock(resolvedBlock)
                .roomNumber(s.getRoomNumber())
                .status(s.getStatus())
                .createdBy(s.getCreatedBy())
                .build();
    }

    private WardenDto mapToWardenDto(Warden w) {
        return mapToWardenDto(w, studentRepository.findAll());
    }

    private WardenDto mapToWardenDto(Warden w, List<Student> allStudents) {
        Object mappedId = w.getId();
        try {
            if (w.getId() != null && w.getId().matches("\\d+")) {
                mappedId = Long.parseLong(w.getId());
            }
        } catch (Exception e) {}
        String name = w.getFullName() != null && !w.getFullName().isBlank() ? w.getFullName() : "Surya R";
        String block = w.getHostelBlock() != null && !w.getHostelBlock().isBlank() ? w.getHostelBlock() : "Block D";
        String status = w.getStatus() != null && !w.getStatus().isBlank() ? w.getStatus() : "ACTIVE";

        String cleanBlock = block.replaceAll("(?i)block\\s*", "").trim();
        long studentCount = allStudents.stream()
                .filter(s -> {
                    if (s.getHostelBlock() == null) return true;
                    String sb = s.getHostelBlock().replaceAll("(?i)block\\s*", "").trim();
                    return sb.isEmpty() || cleanBlock.isEmpty() || sb.equalsIgnoreCase(cleanBlock) || sb.toLowerCase().contains(cleanBlock.toLowerCase()) || cleanBlock.toLowerCase().contains(sb.toLowerCase());
                })
                .count();

        int finalCount = (int) studentCount;

        return WardenDto.builder()
                .id(mappedId)
                .userId(w.getUserId())
                .username(w.getUsername())
                .fullName(name)
                .name(name)
                .email(w.getEmail())
                .phone(w.getPhone())
                .hostelBlock(block)
                .block(block)
                .officePhone(w.getOfficePhone())
                .status(status)
                .studentsManaged(finalCount)
                .joinedDate("2024-01-15")
                .build();
    }

    private AdminDto mapToAdminDto(Admin a) {
        Long numericId = null;
        try {
            if (a.getId() != null) numericId = Long.parseLong(a.getId().replaceAll("\\D+", ""));
        } catch (Exception e) {}
        return AdminDto.builder()
                .id(numericId)
                .userId(a.getUserId())
                .username(a.getUsername())
                .fullName(a.getFullName())
                .email(a.getEmail())
                .phone(a.getPhone())
                .department(a.getDepartment())
                .build();
    }

    private RoomDto mapToRoomDto(Room r) {
        String rmNum = r.getRoomNumber() != null ? r.getRoomNumber().trim().toUpperCase() : "";
        int occupied = r.getOccupiedBeds() != null ? r.getOccupiedBeds() : 0;
        return mapToRoomDto(r, rmNum.isEmpty() ? Collections.emptyMap() : Map.of(rmNum, occupied));
    }

    private RoomDto mapToRoomDto(Room r, Map<String, Integer> occupancyByRoom) {
        Long numericId = null;
        try {
            if (r.getId() != null) numericId = Long.parseLong(r.getId().replaceAll("\\D+", ""));
        } catch (Exception e) {}

        String rmNum = r.getRoomNumber() != null ? r.getRoomNumber().trim() : "";
        String resolvedBlock = resolveHostelBlock(rmNum, r.getHostelBlock());

        int capacity = r.getCapacity() != null ? r.getCapacity() : 2;
        int occupied = occupancyByRoom.getOrDefault(rmNum.toUpperCase(), r.getOccupiedBeds() != null ? r.getOccupiedBeds() : 0);
        String status = r.getStatus();
        if (status == null || !"MAINTENANCE".equalsIgnoreCase(status)) {
            if (occupied >= capacity) {
                status = "FULL";
            } else if (occupied > 0) {
                status = "OCCUPIED";
            } else {
                status = "VACANT";
            }
        }

        return RoomDto.builder()
                .id(numericId)
                .roomNumber(rmNum)
                .hostelBlock(resolvedBlock)
                .capacity(capacity)
                .occupiedBeds(occupied)
                .status(status)
                .build();
    }

    private AttendanceDto mapToAttendanceDto(Attendance a) {
        Object mappedId = a.getId();
        Object mappedStudentId = a.getStudentId();
        try {
            if (a.getId() != null && a.getId().matches("\\d+")) mappedId = Long.parseLong(a.getId());
            if (a.getStudentId() != null && a.getStudentId().matches("\\d+")) mappedStudentId = Long.parseLong(a.getStudentId());
        } catch (Exception e) {}
        return AttendanceDto.builder()
                .id(mappedId)
                .studentId(mappedStudentId)
                .studentName(a.getStudentName())
                .rollNumber(a.getRollNumber())
                .roomNumber(a.getRoomNumber())
                .attendanceDate(a.getAttendanceDate())
                .status(a.getStatus())
                .remarks(a.getRemarks())
                .build();
    }

    private ComplaintDto mapToComplaintDto(Complaint c) {
        Object mappedStudentId = c.getStudentId();
        try {
            if (c.getStudentId() != null && c.getStudentId().matches("\\d+")) {
                mappedStudentId = Long.parseLong(c.getStudentId());
            }
        } catch (Exception e) {}
        return ComplaintDto.builder()
                .id(c.getId())
                .studentId(mappedStudentId)
                .studentName(c.getStudentName())
                .roomNumber(c.getRoomNumber())
                .category(c.getCategory())
                .title(c.getTitle())
                .description(c.getDescription())
                .status(c.getStatus())
                .priority(c.getPriority())
                .createdAt(c.getCreatedAt())
                .updatedAt(c.getUpdatedAt())
                .build();
    }

    private LeaveRequestDto mapToLeaveRequestDto(LeaveRequest l) {
        Object mappedStudentId = l.getStudentId();
        try {
            if (l.getStudentId() != null && l.getStudentId().matches("\\d+")) {
                mappedStudentId = Long.parseLong(l.getStudentId());
            }
        } catch (Exception e) {}

        String resolvedName = l.getStudentName();
        if (resolvedName == null || resolvedName.isBlank() || resolvedName.equalsIgnoreCase("Student")) {
            Student student = null;
            if (l.getStudentId() != null && !l.getStudentId().isBlank()) {
                student = studentRepository.findById(l.getStudentId()).orElse(null);
            }
            resolvedName = (student != null && student.getFullName() != null && !student.getFullName().isBlank())
                    ? student.getFullName()
                    : "Student";
        }

        String resolvedRoom = l.getRoomNumber();
        if (resolvedRoom == null || resolvedRoom.isBlank() || resolvedRoom.equalsIgnoreCase("Unassigned")) {
            Student student = null;
            if (l.getStudentId() != null && !l.getStudentId().isBlank()) {
                student = studentRepository.findById(l.getStudentId()).orElse(null);
            }
            resolvedRoom = (student != null && student.getRoomNumber() != null && !student.getRoomNumber().isBlank())
                    ? student.getRoomNumber()
                    : "Unassigned";
        }

        return LeaveRequestDto.builder()
                .id(l.getId())
                .studentId(mappedStudentId)
                .studentName(resolvedName)
                .roomNumber(resolvedRoom)
                .startDate(l.getStartDate())
                .endDate(l.getEndDate())
                .reason(l.getReason())
                .status(l.getStatus())
                .wardenRemarks(l.getWardenRemarks())
                .createdAt(l.getCreatedAt())
                .build();
    }

    // --- HOSTEL BLOCKS ---
    @Override
    @Cacheable(cacheNames = "hostelBlocks", key = "'all'")
    public List<HostelBlock> getAllHostelBlocks() {
        return hostelBlockRepository.findAll();
    }

    @Override
    public HostelBlock createHostelBlock(HostelBlock block) {
        HostelBlock saved = hostelBlockRepository.save(block);
        evictCaches("hostelBlocks", "staffDashboard");
        return saved;
    }

    @Override
    public HostelBlock updateHostelBlock(String id, HostelBlock block) {
        HostelBlock existing = hostelBlockRepository.findById(id)
                .orElseGet(() -> hostelBlockRepository.findAll().stream()
                        .filter(b -> id.equalsIgnoreCase(b.getId()) || (b.getName() != null && id.equalsIgnoreCase(b.getName())))
                        .findFirst()
                        .orElseGet(() -> {
                            block.setId(id);
                            return hostelBlockRepository.save(block);
                        }));
        if (block.getName() != null) existing.setName(block.getName());
        if (block.getType() != null) existing.setType(block.getType());
        if (block.getFloors() != null) existing.setFloors(block.getFloors());
        if (block.getRooms() != null) existing.setRooms(block.getRooms());
        if (block.getOccupied() != null) existing.setOccupied(block.getOccupied());
        if (block.getStudents() != null) existing.setStudents(block.getStudents());
        if (block.getWarden() != null) existing.setWarden(block.getWarden());
        HostelBlock saved = hostelBlockRepository.save(existing);
        evictCaches("hostelBlocks", "staffDashboard");
        return saved;
    }

    @Override
    public void deleteHostelBlock(String id) {
        HostelBlock existing = hostelBlockRepository.findById(id)
                .orElseGet(() -> hostelBlockRepository.findAll().stream()
                        .filter(b -> id.equalsIgnoreCase(b.getId()) || (b.getName() != null && id.equalsIgnoreCase(b.getName())))
                        .findFirst().orElse(null));
        if (existing != null) {
            hostelBlockRepository.delete(existing);
        } else if (hostelBlockRepository.existsById(id)) {
            hostelBlockRepository.deleteById(id);
        }
        evictCaches("hostelBlocks", "staffDashboard");
    }

    @Override
    public AISafetyAnalyticsDto getAISafetyAnalytics(Authentication auth) {
        List<Map<String, Object>> alerts = new ArrayList<>();
        List<Map<String, Object>> attendanceRisks = new ArrayList<>();
        Map<String, Object> utilitySpikes = new HashMap<>();
        List<Map<String, Object>> visitorRisks = new ArrayList<>();

        List<Complaint> complaints;
        if (isStudentOnly(auth)) {
            StudentIdentity identity = resolveStudentIdentity(auth.getName());
            complaints = identity.ownedIds().isEmpty()
                    ? Collections.emptyList()
                    : complaintRepository.findByStudentIdIn(identity.ownedIds());
        } else {
            complaints = complaintRepository.findAll();
        }
        long pendingPlumbing = complaints.stream()
                .filter(c -> "PENDING".equalsIgnoreCase(c.getStatus()) && c.getCategory() != null && c.getCategory().toUpperCase().contains("PLUMB"))
                .count();

        if (pendingPlumbing > 0) {
            Map<String, Object> alert1 = new HashMap<>();
            alert1.put("id", "ALT-101");
            alert1.put("title", "Active Plumbing Complaints Detected");
            alert1.put("category", "Infrastructure Safety");
            alert1.put("riskLevel", "Low");
            alert1.put("description", pendingPlumbing + " unresolved plumbing complaint(s) logged.");
            alert1.put("recommendation", "Dispatch maintenance team to inspect water leakage risks.");
            alerts.add(alert1);
        } else {
            Map<String, Object> alert1 = new HashMap<>();
            alert1.put("id", "ALT-100");
            alert1.put("title", "All Hostels Operating Safely");
            alert1.put("category", "General Safety");
            alert1.put("riskLevel", "Low");
            alert1.put("description", "No active high-risk safety hazards detected.");
            alert1.put("recommendation", "Continue routine block inspections.");
            alerts.add(alert1);
        }

        utilitySpikes.put("forecastedElectricity", 1562);
        utilitySpikes.put("forecastedWater", 8610);
        utilitySpikes.put("warning", "No consumption spikes detected.");

        return AISafetyAnalyticsDto.builder()
                .alerts(alerts)
                .attendanceRisks(attendanceRisks)
                .utilitySpikes(utilitySpikes)
                .visitorRisks(visitorRisks)
                .build();
    }
}
