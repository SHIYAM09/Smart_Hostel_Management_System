package com.hostel.authz.service;

import com.hostel.authz.client.OracleAuthClient;
import com.hostel.authz.controller.*;
import com.hostel.authz.dto.CreateStudentRequest;
import com.hostel.authz.dto.StudentDto;
import com.hostel.authz.entity.Role;
import com.hostel.authz.entity.Student;
import com.hostel.authz.entity.User;
import com.hostel.authz.repository.*;
import com.hostel.authz.security.*;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DualDatabaseIntegrationTest {

    @Mock private AuthorizationService authorizationService;
    @Mock private JwtUtil jwtUtil;
    @Mock private UserRepository userRepository;
    @Mock private StudentRepository studentRepository;
    @Mock private WardenRepository wardenRepository;
    @Mock private AdminRepository adminRepository;
    @Mock private RoomRepository roomRepository;
    @Mock private RoomAllocationRepository roomAllocationRepository;
    @Mock private AttendanceRepository attendanceRepository;
    @Mock private ComplaintRepository complaintRepository;
    @Mock private FeedbackRepository feedbackRepository;
    @Mock private VisitorRepository visitorRepository;
    @Mock private VisitorLogRepository visitorLogRepository;
    @Mock private LeaveRequestRepository leaveRequestRepository;
    @Mock private MessMenuRepository messMenuRepository;
    @Mock private MessFeedbackRepository messFeedbackRepository;
    @Mock private FoodWastageRepository foodWastageRepository;
    @Mock private ResourceItemRepository resourceItemRepository;
    @Mock private UtilityMonitoringRepository utilityMonitoringRepository;
    @Mock private NotificationRepository notificationRepository;
    @Mock private HostelBlockRepository hostelBlockRepository;
    @Mock private OracleAuthClient oracleAuthClient;

    private HostelManagementServiceImpl hostelService;
    private AccountReconciliationService reconciliationService;
    private MockMvc studentMockMvc;
    private MockMvc authFallbackMockMvc;

    @BeforeEach
    void setUp() {
        hostelService = new HostelManagementServiceImpl(
                userRepository, studentRepository, wardenRepository, adminRepository,
                roomRepository, roomAllocationRepository, attendanceRepository, complaintRepository,
                feedbackRepository, visitorRepository, visitorLogRepository, leaveRequestRepository,
                messMenuRepository, messFeedbackRepository, foodWastageRepository, resourceItemRepository,
                utilityMonitoringRepository, notificationRepository, hostelBlockRepository
        );
        ReflectionTestUtils.setField(hostelService, "oracleAuthClient", oracleAuthClient);

        reconciliationService = new AccountReconciliationService(userRepository, studentRepository, oracleAuthClient);

        InternalServiceAuthFilter internalFilter = new InternalServiceAuthFilter();
        ReflectionTestUtils.setField(internalFilter, "internalServiceKey", "test-internal-secret");

        studentMockMvc = MockMvcBuilders.standaloneSetup(new StudentController(hostelService))
                .addFilters(internalFilter)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();

        AuthorizationController disabledFallbackController = new AuthorizationController(
                authorizationService, jwtUtil, userRepository, studentRepository, null);
        ReflectionTestUtils.setField(disabledFallbackController, "allowLocalMongoFallback", false);

        authFallbackMockMvc = MockMvcBuilders.standaloneSetup(disabledFallbackController)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void wardenAddsStudentAcrossOracleAndMongoDbLinksUniqueOracleUserId() {
        when(oracleAuthClient.isConfigured()).thenReturn(true);
        when(studentRepository.findByEmailIgnoreCase("sathish@example.com")).thenReturn(Optional.empty());
        when(studentRepository.findByRollNumberIgnoreCase("123456")).thenReturn(Optional.empty());
        when(oracleAuthClient.provisionStudentUser(any(), eq("sathish@example.com")))
                .thenReturn(Map.of("userId", 101L, "email", "sathish@example.com", "profileStatus", "PENDING_PROFILE"));
        when(studentRepository.findByOracleUserId(101L)).thenReturn(Optional.empty());
        when(studentRepository.save(any(Student.class))).thenAnswer(inv -> {
            Student s = inv.getArgument(0);
            s.setId("6b2a1888f24acf375881699f");
            return s;
        });

        CreateStudentRequest req = CreateStudentRequest.builder()
                .fullName("Sathish")
                .rollNumber("123456")
                .email("Sathish@Example.com")
                .password("sathishPass1")
                .department("CSE")
                .yearOfStudy(3)
                .roomNumber("D-214")
                .hostelBlock("Block D")
                .build();

        StudentDto created = hostelService.createStudent(req);

        assertEquals("6b2a1888f24acf375881699f", created.getId());
        assertEquals(101L, created.getOracleUserId());
        assertEquals("123456", created.getRollNumber());
        assertEquals("ACTIVE", created.getProfileStatus());
        verify(oracleAuthClient).markOracleProfileActive(101L);
    }

    @Test
    void crossDatabasePartialFailureRetainsOraclePendingStateAndRetryIsIdempotent() {
        when(oracleAuthClient.isConfigured()).thenReturn(true);
        when(studentRepository.findByEmailIgnoreCase("retry@example.com")).thenReturn(Optional.empty());
        when(studentRepository.findByRollNumberIgnoreCase("R-909")).thenReturn(Optional.empty());
        when(oracleAuthClient.provisionStudentUser(any(), eq("retry@example.com")))
                .thenReturn(Map.of("userId", 202L, "email", "retry@example.com", "profileStatus", "PENDING_PROFILE"));
        when(studentRepository.findByOracleUserId(202L)).thenReturn(Optional.empty());

        // Attempt 1: Oracle succeeds, MongoDB fails
        when(studentRepository.save(any(Student.class))).thenThrow(new RuntimeException("Mongo connection drop"));

        CreateStudentRequest req = CreateStudentRequest.builder()
                .fullName("Retry Student")
                .rollNumber("R-909")
                .email("retry@example.com")
                .password("pass123")
                .build();

        BadRequestException ex = assertThrows(BadRequestException.class, () -> hostelService.createStudent(req));
        assertTrue(ex.getMessage().contains("pending profile completion"));
        verify(oracleAuthClient, never()).markOracleProfileActive(any());

        // Attempt 2: Retry with same email returns existing oracleUserId=202 and completes MongoDB save cleanly
        reset(studentRepository);
        when(studentRepository.findByEmailIgnoreCase("retry@example.com")).thenReturn(Optional.empty());
        when(studentRepository.findByRollNumberIgnoreCase("R-909")).thenReturn(Optional.empty());
        when(studentRepository.findByOracleUserId(202L)).thenReturn(Optional.empty());
        when(studentRepository.save(any(Student.class))).thenAnswer(inv -> {
            Student s = inv.getArgument(0);
            s.setId("mongo-retry-202");
            return s;
        });

        StudentDto retried = hostelService.createStudent(req);
        assertEquals(202L, retried.getOracleUserId());
        assertEquals("mongo-retry-202", retried.getId());
        verify(oracleAuthClient).markOracleProfileActive(202L);
    }

    @Test
    void studentIdentityResolvesDirectlyViaOracleUserIdClaimInSecurityContext() throws Exception {
        Student stuA = Student.builder()
                .id("mongo-stu-a")
                .oracleUserId(301L)
                .userId(301L)
                .fullName("Student A")
                .rollNumber("CS301")
                .email("a@example.com")
                .department("CSE")
                .yearOfStudy(3)
                .roomNumber("D-214")
                .hostelBlock("Block D")
                .status("ACTIVE")
                .build();

        when(studentRepository.findByOracleUserId(301L)).thenReturn(Optional.of(stuA));

        UsernamePasswordAuthenticationToken auth = new UsernamePasswordAuthenticationToken(
                "a@example.com", null, List.of(new SimpleGrantedAuthority("ROLE_STUDENT")));
        auth.setDetails(new AuthenticatedUserDetails(301L, "a@example.com", "a@example.com", null));
        SecurityContextHolder.getContext().setAuthentication(auth);

        studentMockMvc.perform(get("/api/v1/students/me").principal(auth))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value("mongo-stu-a"))
                .andExpect(jsonPath("$.data.oracleUserId").value(301))
                .andExpect(jsonPath("$.data.rollNumber").value("CS301"));

        // Attempting to inspect another student's profile returns 403
        studentMockMvc.perform(get("/api/v1/students/mongo-stu-b").principal(auth))
                .andExpect(status().isForbidden());

        // Internal student endpoints reject missing X-Internal-Service-Key
        studentMockMvc.perform(get("/api/v1/students/by-oracle-user/301"))
                .andExpect(status().isForbidden());

        // Internal student endpoints succeed with valid X-Internal-Service-Key
        studentMockMvc.perform(get("/api/v1/students/by-oracle-user/301")
                        .header(InternalServiceAuthFilter.INTERNAL_HEADER, "test-internal-secret"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.oracleUserId").value(301));
    }

    @Test
    void mongoFallbackAuthIsDisabledWhenFlagIsFalse() throws Exception {
        authFallbackMockMvc.perform(post("/api/v1/authz/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"usernameOrEmail":"a@example.com","password":"password123"}
                                """))
                .andExpect(status().isGone())
                .andExpect(jsonPath("$.success").value(false));
    }

    @Test
    void accountReconciliationLinksExistingProfilesAndMigratesLegacyUsersNonDestructively() {
        User legacyUser = User.builder()
                .id("mongo-u-1")
                .username("legacy_student")
                .email("legacy@example.com")
                .password("$2a$10$hashedPassword")
                .fullName("Legacy Student")
                .roles(Set.of(Role.builder().id("ROLE_STUDENT").name("ROLE_STUDENT").build()))
                .build();
        Student unlinkedStudent = Student.builder()
                .id("mongo-s-1")
                .fullName("Legacy Student")
                .email("legacy@example.com")
                .rollNumber("LEG-1")
                .build();
        Student orphan = Student.builder()
                .id("mongo-orphan")
                .fullName("Orphan Profile")
                .email("orphan@example.com")
                .build();

        when(userRepository.findAll()).thenReturn(List.of(legacyUser));
        when(studentRepository.findAll()).thenReturn(List.of(unlinkedStudent, orphan));
        when(oracleAuthClient.isConfigured()).thenReturn(true);
        when(oracleAuthClient.lookupOracleUser("legacy@example.com")).thenReturn(null);
        when(oracleAuthClient.lookupOracleUser("orphan@example.com")).thenReturn(null);
        when(oracleAuthClient.migrateLegacyUser(legacyUser)).thenReturn(Map.of("userId", 501L));

        Map<String, Object> report = reconciliationService.reconcileAccounts(false);

        assertEquals(1, report.get("migratedToOracleCount"));
        assertEquals(1, report.get("matchedNewlyLinkedCount"));
        assertEquals(List.of("mongo-orphan (orphan@example.com)"), report.get("orphanedProfiles"));
        verify(studentRepository).save(argThat(s -> Long.valueOf(501L).equals(s.getOracleUserId())));
        verify(userRepository, never()).delete(any());
        verify(studentRepository, never()).delete(any());
    }
}
