package com.hostel.authz.service;

import com.hostel.authz.controller.AuthorizationController;
import com.hostel.authz.controller.StudentController;
import com.hostel.authz.dto.CreateStudentRequest;
import com.hostel.authz.dto.StudentDto;
import com.hostel.authz.entity.Role;
import com.hostel.authz.entity.Student;
import com.hostel.authz.entity.User;
import com.hostel.authz.repository.*;
import com.hostel.authz.security.DuplicateResourceException;
import com.hostel.authz.security.GlobalExceptionHandler;
import com.hostel.authz.security.JwtUtil;
import com.hostel.authz.security.ResourceNotFoundException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class RegistrationAndWardenStudentTest {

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

    @InjectMocks
    private HostelManagementServiceImpl hostelService;

    private AuthorizationController authController;
    private StudentController studentController;
    private MockMvc authMockMvc;
    private MockMvc studentMockMvc;

    private static final BCryptPasswordEncoder ENCODER = new BCryptPasswordEncoder();

    @BeforeEach
    void setUp() {
        authController = new AuthorizationController(authorizationService, jwtUtil, userRepository, studentRepository, null);
        studentController = new StudentController(hostelService);

        authMockMvc = MockMvcBuilders.standaloneSetup(authController)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();

        studentMockMvc = MockMvcBuilders.standaloneSetup(studentController)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void registerWithNewEmailSucceedsAndNormalizesEmail() throws Exception {
        when(userRepository.findByEmailIgnoreCase("alice@example.com")).thenReturn(Optional.empty());
        when(studentRepository.findByEmailIgnoreCase("alice@example.com")).thenReturn(Optional.empty());
        when(userRepository.findByUsernameIgnoreCase("alice")).thenReturn(Optional.empty());
        when(jwtUtil.generateToken(eq("alice"), any())).thenReturn("jwt-alice-token");

        when(userRepository.save(any(User.class))).thenAnswer(inv -> {
            User u = inv.getArgument(0);
            u.setId("user-alice-1");
            return u;
        });
        when(studentRepository.save(any(Student.class))).thenAnswer(inv -> {
            Student s = inv.getArgument(0);
            s.setId("stu-alice-1");
            return s;
        });

        String payload = """
                {
                  "username": "alice",
                  "email": "  ALICE@Example.COM ",
                  "password": "password123",
                  "phone": "9876543210",
                  "department": "IT",
                  "yearOfStudy": 2
                }
                """;

        authMockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.email").value("alice@example.com"))
                .andExpect(jsonPath("$.data.studentId").value("stu-alice-1"))
                .andExpect(jsonPath("$.data.authUserId").value("user-alice-1"));

        ArgumentCaptor<User> userCaptor = ArgumentCaptor.forClass(User.class);
        verify(userRepository).save(userCaptor.capture());
        assertEquals("alice@example.com", userCaptor.getValue().getEmail());
        assertEquals("SELF", userCaptor.getValue().getCreatedBy());
        assertTrue(ENCODER.matches("password123", userCaptor.getValue().getPassword()));

        ArgumentCaptor<Student> stuCaptor = ArgumentCaptor.forClass(Student.class);
        verify(studentRepository).save(stuCaptor.capture());
        assertEquals("user-alice-1", stuCaptor.getValue().getAuthUserId());
        assertNull(stuCaptor.getValue().getRollNumber());
    }

    @Test
    void registerWithExistingSelfRegisteredEmailReturnsConflict() throws Exception {
        User existing = User.builder()
                .id("u-existing")
                .username("alice")
                .email("alice@example.com")
                .createdBy("SELF")
                .build();
        when(userRepository.findByEmailIgnoreCase("alice@example.com")).thenReturn(Optional.of(existing));

        String payload = """
                {
                  "username": "alice2",
                  "email": "  ALICE@Example.COM ",
                  "password": "password123"
                }
                """;

        authMockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value("This email is already registered. Please log in using your existing account."));

        verify(userRepository, never()).save(any());
        verify(studentRepository, never()).save(any());
    }

    @Test
    void registerWithWardenCreatedEmailShowsScenarioBMessage() throws Exception {
        User existingWardenUser = User.builder()
                .id("u-sathish")
                .username("sathish@example.com")
                .email("sathish@example.com")
                .createdBy("WARDEN")
                .build();
        when(userRepository.findByEmailIgnoreCase("sathish@example.com")).thenReturn(Optional.of(existingWardenUser));

        String payload = """
                {
                  "username": "sathish",
                  "email": "Sathish@Example.com",
                  "password": "password123"
                }
                """;

        authMockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value("Your account has already been created by your warden. Please log in."));

        verify(userRepository, never()).save(any());
        verify(studentRepository, never()).save(any());
    }

    @Test
    void registerRollsBackUserIfStudentSaveFails() throws Exception {
        when(userRepository.findByEmailIgnoreCase("rollback@example.com")).thenReturn(Optional.empty());
        when(studentRepository.findByEmailIgnoreCase("rollback@example.com")).thenReturn(Optional.empty());
        when(userRepository.findByUsernameIgnoreCase("rollback")).thenReturn(Optional.empty());

        when(userRepository.save(any(User.class))).thenAnswer(inv -> {
            User u = inv.getArgument(0);
            u.setId("u-rollback-1");
            return u;
        });
        when(studentRepository.save(any(Student.class))).thenThrow(new RuntimeException("Simulated DB write failure"));

        String payload = """
                {
                  "username": "rollback",
                  "email": "rollback@example.com",
                  "password": "password123"
                }
                """;

        authMockMvc.perform(post("/api/v1/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.success").value(false));

        verify(userRepository).deleteById("u-rollback-1");
    }

    @Test
    void wardenAddsNewStudentCreatesLinkedUserAndProfileAndAllowsImmediateLogin() throws Exception {
        when(userRepository.findByEmailIgnoreCase("sathish@example.com")).thenReturn(Optional.empty());
        when(studentRepository.findByEmailIgnoreCase("sathish@example.com")).thenReturn(Optional.empty());
        when(studentRepository.findByRollNumberIgnoreCase("123456")).thenReturn(Optional.empty());
        when(userRepository.findByUsernameIgnoreCase("sathish@example.com")).thenReturn(Optional.empty());

        final User[] savedUserHolder = new User[1];
        final Student[] savedStudentHolder = new Student[1];

        when(userRepository.save(any(User.class))).thenAnswer(inv -> {
            User u = inv.getArgument(0);
            u.setId("auth-sathish-1");
            savedUserHolder[0] = u;
            return u;
        });
        when(studentRepository.save(any(Student.class))).thenAnswer(inv -> {
            Student s = inv.getArgument(0);
            s.setId("stu-sathish-1");
            savedStudentHolder[0] = s;
            return s;
        });

        CreateStudentRequest req = CreateStudentRequest.builder()
                .fullName("Sathish")
                .rollNumber("123456")
                .email("  SATHISH@Example.com ")
                .password("sathishPass1")
                .phone("9876543210")
                .department("CSE")
                .yearOfStudy(3)
                .roomNumber("D-214")
                .hostelBlock("Block D")
                .status("ACTIVE")
                .build();

        StudentDto created = hostelService.createStudent(req);

        assertEquals("stu-sathish-1", created.getId());
        assertEquals("auth-sathish-1", created.getAuthUserId());
        assertEquals("Sathish", created.getFullName());
        assertEquals("123456", created.getRollNumber());
        assertEquals("sathish@example.com", created.getEmail());
        assertEquals("CSE", created.getDepartment());
        assertEquals(3, created.getYearOfStudy());
        assertEquals("D-214", created.getRoomNumber());
        assertEquals("Block D", created.getHostelBlock());
        assertEquals("WARDEN", created.getCreatedBy());

        assertNotNull(savedUserHolder[0]);
        assertEquals("ROLE_STUDENT", savedUserHolder[0].getRoles().iterator().next().getName());
        assertEquals("WARDEN", savedUserHolder[0].getCreatedBy());
        assertTrue(ENCODER.matches("sathishPass1", savedUserHolder[0].getPassword()));

        // Verify warden-created student logs in immediately and auto-populates profile details
        when(userRepository.findFirstByUsernameIgnoreCaseOrEmailIgnoreCase("sathish@example.com", "sathish@example.com"))
                .thenReturn(Optional.of(savedUserHolder[0]));
        when(studentRepository.findByAuthUserId("auth-sathish-1")).thenReturn(Optional.of(savedStudentHolder[0]));
        when(jwtUtil.generateToken(eq("sathish@example.com"), any())).thenReturn("jwt-sathish-token");

        authMockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"usernameOrEmail":"sathish@example.com","password":"sathishPass1"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.accessToken").value("jwt-sathish-token"))
                .andExpect(jsonPath("$.data.fullName").value("Sathish"))
                .andExpect(jsonPath("$.data.rollNumber").value("123456"))
                .andExpect(jsonPath("$.data.department").value("CSE"))
                .andExpect(jsonPath("$.data.yearOfStudy").value(3))
                .andExpect(jsonPath("$.data.roomNumber").value("D-214"))
                .andExpect(jsonPath("$.data.hostelBlock").value("Block D"))
                .andExpect(jsonPath("$.data.studentId").value("stu-sathish-1"))
                .andExpect(jsonPath("$.data.profileMissing").value(false));

        // Verify GET /api/v1/students/me loads Sathish's warden-entered details
        when(userRepository.findByUsername("sathish@example.com")).thenReturn(Optional.of(savedUserHolder[0]));
        Authentication authSathish = new UsernamePasswordAuthenticationToken(
                "sathish@example.com", "n/a", List.of(new SimpleGrantedAuthority("ROLE_STUDENT")));
        SecurityContextHolder.getContext().setAuthentication(authSathish);

        studentMockMvc.perform(get("/api/v1/students/me").principal(authSathish))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.fullName").value("Sathish"))
                .andExpect(jsonPath("$.data.rollNumber").value("123456"))
                .andExpect(jsonPath("$.data.department").value("CSE"))
                .andExpect(jsonPath("$.data.yearOfStudy").value(3))
                .andExpect(jsonPath("$.data.roomNumber").value("D-214"));
    }

    @Test
    void wardenAddsStudentWithDuplicateEmailIsBlockedWithConflict() throws Exception {
        User existing = User.builder().id("u1").email("sathish@example.com").username("sathish@example.com").build();
        when(userRepository.findByEmailIgnoreCase("sathish@example.com")).thenReturn(Optional.of(existing));

        Authentication authWarden = new UsernamePasswordAuthenticationToken(
                "warden", "n/a", List.of(new SimpleGrantedAuthority("ROLE_WARDEN")));
        SecurityContextHolder.getContext().setAuthentication(authWarden);

        String body = """
                {
                  "rollNumber": "123456",
                  "fullName": "Sathish",
                  "email": "Sathish@Example.com",
                  "password": "password123",
                  "department": "CSE",
                  "yearOfStudy": 3,
                  "roomNumber": "D-214"
                }
                """;

        studentMockMvc.perform(post("/api/v1/students").principal(authWarden)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value("A user with this email is already registered."));

        verify(userRepository, never()).save(any());
        verify(studentRepository, never()).save(any());
    }

    @Test
    void wardenAddStudentRollsBackUserWhenStudentSaveThrowsDuplicateKey() {
        when(userRepository.findByEmailIgnoreCase("dup@example.com")).thenReturn(Optional.empty());
        when(studentRepository.findByEmailIgnoreCase("dup@example.com")).thenReturn(Optional.empty());
        when(studentRepository.findByRollNumberIgnoreCase("999001")).thenReturn(Optional.empty());
        when(userRepository.findByUsernameIgnoreCase("dup@example.com")).thenReturn(Optional.empty());

        when(userRepository.save(any(User.class))).thenAnswer(inv -> {
            User u = inv.getArgument(0);
            u.setId("u-temp-dup");
            return u;
        });
        when(studentRepository.save(any(Student.class))).thenThrow(new DuplicateKeyException("dup key"));

        CreateStudentRequest req = CreateStudentRequest.builder()
                .fullName("Dup")
                .rollNumber("999001")
                .email("dup@example.com")
                .password("password123")
                .build();

        assertThrows(DuplicateResourceException.class, () -> hostelService.createStudent(req));
        verify(userRepository).deleteById("u-temp-dup");
    }

    @Test
    void missingProfileScenarioEReturnsMeaningfulErrorAndDoesNotCreateDuplicate() throws Exception {
        User orphanUser = User.builder()
                .id("u-orphan-1")
                .username("orphan@example.com")
                .email("orphan@example.com")
                .password(ENCODER.encode("password123"))
                .fullName("Orphan Student")
                .roles(Set.of(Role.builder().id("ROLE_STUDENT").name("ROLE_STUDENT").build()))
                .build();

        when(userRepository.findFirstByUsernameIgnoreCaseOrEmailIgnoreCase("orphan@example.com", "orphan@example.com"))
                .thenReturn(Optional.of(orphanUser));
        when(userRepository.findByUsername("orphan@example.com")).thenReturn(Optional.of(orphanUser));
        when(studentRepository.findByAuthUserId("u-orphan-1")).thenReturn(Optional.empty());
        when(studentRepository.findByUserId(anyLong())).thenReturn(Optional.empty());
        when(studentRepository.findByEmailIgnoreCase("orphan@example.com")).thenReturn(Optional.empty());
        when(studentRepository.findByRollNumberIgnoreCase("orphan@example.com")).thenReturn(Optional.empty());
        when(studentRepository.findAll()).thenReturn(Collections.emptyList());
        when(jwtUtil.generateToken(eq("orphan@example.com"), any())).thenReturn("jwt-orphan");

        authMockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"usernameOrEmail":"orphan@example.com","password":"password123"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.profileMissing").value(true));

        Authentication authOrphan = new UsernamePasswordAuthenticationToken(
                "orphan@example.com", "n/a", List.of(new SimpleGrantedAuthority("ROLE_STUDENT")));
        SecurityContextHolder.getContext().setAuthentication(authOrphan);

        studentMockMvc.perform(get("/api/v1/students/me").principal(authOrphan))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value("Student profile not found for your account. Please contact your warden or administrator."));

        verify(userRepository, never()).save(any());
        verify(studentRepository, never()).save(any());
    }

    @Test
    void studentCannotAccessOrModifyAnotherProfileOrProtectedFields() throws Exception {
        User userA = User.builder()
                .id("u-a")
                .username("studenta@example.com")
                .email("studenta@example.com")
                .roles(Set.of(Role.builder().id("ROLE_STUDENT").name("ROLE_STUDENT").build()))
                .build();
        Student studentA = Student.builder()
                .id("stu-a")
                .authUserId("u-a")
                .userId(101L)
                .fullName("Student A")
                .email("studenta@example.com")
                .rollNumber("ROLL-A")
                .department("CSE")
                .yearOfStudy(2)
                .roomNumber("D-101")
                .hostelBlock("Block D")
                .status("ACTIVE")
                .createdBy("WARDEN")
                .build();

        when(userRepository.findByUsername("studenta@example.com")).thenReturn(Optional.of(userA));
        when(studentRepository.findByAuthUserId("u-a")).thenReturn(Optional.of(studentA));
        when(studentRepository.save(any(Student.class))).thenAnswer(inv -> inv.getArgument(0));

        Authentication authA = new UsernamePasswordAuthenticationToken(
                "studenta@example.com", "n/a", List.of(new SimpleGrantedAuthority("ROLE_STUDENT")));
        SecurityContextHolder.getContext().setAuthentication(authA);

        // Accessing Student B's profile by ID must return HTTP 403
        studentMockMvc.perform(get("/api/v1/students/stu-b").principal(authA))
                .andExpect(status().isForbidden());

        // Attempting to change rollNumber/status via PUT /me must ignore protected fields
        studentMockMvc.perform(put("/api/v1/students/me").principal(authA)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"rollNumber":"HACKED-999","status":"ADMIN","phone":"9999988888"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.rollNumber").value("ROLL-A"))
                .andExpect(jsonPath("$.data.status").value("ACTIVE"))
                .andExpect(jsonPath("$.data.phone").value("9999988888"));
    }
}
