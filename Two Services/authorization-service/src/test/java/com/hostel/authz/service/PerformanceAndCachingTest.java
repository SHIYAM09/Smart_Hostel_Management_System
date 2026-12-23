package com.hostel.authz.service;

import com.hostel.authz.config.CacheAndPerformanceConfig;
import com.hostel.authz.controller.ComplaintController;
import com.hostel.authz.controller.DashboardController;
import com.hostel.authz.controller.LeaveRequestController;
import com.hostel.authz.controller.StudentController;
import com.hostel.authz.dto.CreateStudentRequest;
import com.hostel.authz.dto.DashboardMetricsDto;
import com.hostel.authz.dto.StudentDto;
import com.hostel.authz.entity.*;
import com.hostel.authz.repository.*;
import com.hostel.authz.security.GlobalExceptionHandler;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.cache.CacheManager;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.LocalDateTime;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class PerformanceAndCachingTest {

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

    private HostelManagementServiceImpl hostelService;
    private CacheManager cacheManager;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        CacheAndPerformanceConfig config = new CacheAndPerformanceConfig();
        cacheManager = config.cacheManager();

        hostelService = new HostelManagementServiceImpl(
                userRepository, studentRepository, wardenRepository, adminRepository,
                roomRepository, roomAllocationRepository, attendanceRepository, complaintRepository,
                feedbackRepository, visitorRepository, visitorLogRepository, leaveRequestRepository,
                messMenuRepository, messFeedbackRepository, foodWastageRepository, resourceItemRepository,
                utilityMonitoringRepository, notificationRepository, hostelBlockRepository
        );
        ReflectionTestUtils.setField(hostelService, "cacheManager", cacheManager);

        mockMvc = MockMvcBuilders.standaloneSetup(
                        new StudentController(hostelService),
                        new ComplaintController(hostelService),
                        new LeaveRequestController(hostelService),
                        new DashboardController(hostelService))
                .addFilters(new CacheAndPerformanceConfig.RequestTimingFilter(null))
                .setControllerAdvice(new GlobalExceptionHandler(), new CacheAndPerformanceConfig.ResponseTimingAdvice())
                .build();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void requestTimingFilterAddsResponseTimeHeaderAndPaginationSlicesResults() throws Exception {
        Authentication adminAuth = new UsernamePasswordAuthenticationToken(
                "admin", "n/a", List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));
        SecurityContextHolder.getContext().setAuthentication(adminAuth);

        Student s1 = Student.builder().id("s1").fullName("Student One").rollNumber("101").roomNumber("D-101").build();
        Student s2 = Student.builder().id("s2").fullName("Student Two").rollNumber("102").roomNumber("D-102").build();
        when(studentRepository.findAll(any(PageRequest.class))).thenReturn(new PageImpl<>(List.of(s1, s2)));

        Complaint c1 = Complaint.builder().id("c1").title("Fan issue").status("PENDING").createdAt(LocalDateTime.now()).build();
        when(complaintRepository.findAllByOrderByCreatedAtDesc(any(Pageable.class))).thenReturn(List.of(c1));

        LeaveRequest l1 = LeaveRequest.builder().id("l1").reason("Home visit").status("PENDING").createdAt(LocalDateTime.now()).build();
        when(leaveRequestRepository.findAllByOrderByCreatedAtDesc(any(Pageable.class))).thenReturn(List.of(l1));

        mockMvc.perform(get("/api/v1/students?page=0&size=2").principal(adminAuth))
                .andExpect(status().isOk())
                .andExpect(header().exists("X-Response-Time-Ms"))
                .andExpect(jsonPath("$.data.length()").value(2));

        mockMvc.perform(get("/api/v1/complaints?page=0&size=1").principal(adminAuth))
                .andExpect(status().isOk())
                .andExpect(header().exists("X-Response-Time-Ms"))
                .andExpect(jsonPath("$.data.length()").value(1));

        mockMvc.perform(get("/api/v1/leave-requests?page=0&size=1").principal(adminAuth))
                .andExpect(status().isOk())
                .andExpect(header().exists("X-Response-Time-Ms"))
                .andExpect(jsonPath("$.data.length()").value(1));
    }

    @Test
    void caffeineCacheManagerStoresAllConfiguredCachesAndEvictsOnStudentCreation() {
        assertNotNull(cacheManager.getCache("staffDashboard"));
        assertNotNull(cacheManager.getCache("studentDashboard"));
        assertNotNull(cacheManager.getCache("students"));
        assertNotNull(cacheManager.getCache("wardens"));
        assertNotNull(cacheManager.getCache("rooms"));
        assertNotNull(cacheManager.getCache("messMenus"));

        cacheManager.getCache("staffDashboard").put("global", DashboardMetricsDto.builder().totalStudents(5L).build());
        cacheManager.getCache("studentDashboard").put("alice@example.com", DashboardMetricsDto.builder().pendingComplaints(2L).build());

        when(userRepository.findByEmailIgnoreCase("new@example.com")).thenReturn(Optional.empty());
        when(studentRepository.findByEmailIgnoreCase("new@example.com")).thenReturn(Optional.empty());
        when(studentRepository.findByRollNumberIgnoreCase("555111")).thenReturn(Optional.empty());
        when(userRepository.findByUsernameIgnoreCase("new@example.com")).thenReturn(Optional.empty());
        when(userRepository.save(any(User.class))).thenAnswer(inv -> {
            User u = inv.getArgument(0);
            u.setId("u-new-1");
            return u;
        });
        when(studentRepository.save(any(Student.class))).thenAnswer(inv -> {
            Student s = inv.getArgument(0);
            s.setId("s-new-1");
            return s;
        });

        StudentDto created = hostelService.createStudent(CreateStudentRequest.builder()
                .fullName("Cache Test Student")
                .rollNumber("555111")
                .email("new@example.com")
                .password("pass123")
                .department("CSE")
                .yearOfStudy(1)
                .roomNumber("D-201")
                .build());

        assertEquals("s-new-1", created.getId());
        assertNull(cacheManager.getCache("staffDashboard").get("global"));
        assertNull(cacheManager.getCache("studentDashboard").get("alice@example.com"));
    }
}
