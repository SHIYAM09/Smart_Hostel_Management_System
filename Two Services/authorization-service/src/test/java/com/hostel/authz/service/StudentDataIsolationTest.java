package com.hostel.authz.service;

import com.hostel.authz.controller.*;
import com.hostel.authz.dto.*;
import com.hostel.authz.entity.*;
import com.hostel.authz.repository.*;
import com.hostel.authz.security.AuthorizationException;
import com.hostel.authz.security.GlobalExceptionHandler;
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
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class StudentDataIsolationTest {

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

    private User userA;
    private User userB;
    private Student studentA;
    private Student studentB;

    private Authentication authStudentA;
    private Authentication authStudentB;
    private Authentication authWarden;
    private Authentication authAdmin;

    private Attendance attA;
    private Attendance attB;
    private LeaveRequest leaveA;
    private LeaveRequest leaveB;
    private Complaint complaintA;
    private Complaint complaintB;
    private Visitor visitorA;
    private Visitor visitorB;

    @BeforeEach
    void setUp() {
        String userAId = "6b2a1888f24acf3758816901";
        String userBId = "6b2a1888f24acf3758816902";
        String studentAId = "6b2a1888f24acf375881699a";
        String studentBId = "6b2a1888f24acf375881699b";

        long numA = (long) Math.abs(userAId.hashCode());
        long numB = (long) Math.abs(userBId.hashCode());

        userA = User.builder()
                .id(userAId)
                .username("student_a")
                .email("student.a@hostel.edu")
                .fullName("Alice Student")
                .phone("9000000001")
                .active(true)
                .roles(Set.of(Role.builder().id("ROLE_STUDENT").name("ROLE_STUDENT").build()))
                .build();

        userB = User.builder()
                .id(userBId)
                .username("student_b")
                .email("student.b@hostel.edu")
                .fullName("Bob Student")
                .phone("9000000002")
                .active(true)
                .roles(Set.of(Role.builder().id("ROLE_STUDENT").name("ROLE_STUDENT").build()))
                .build();

        studentA = Student.builder()
                .id(studentAId)
                .userId(numA)
                .fullName("Alice Student")
                .email("student.a@hostel.edu")
                .phone("9000000001")
                .rollNumber("22CS001")
                .hostelBlock("Block A")
                .roomNumber("A-101")
                .department("CSE")
                .yearOfStudy(3)
                .status("ACTIVE")
                .build();

        studentB = Student.builder()
                .id(studentBId)
                .userId(numB)
                .fullName("Bob Student")
                .email("student.b@hostel.edu")
                .phone("9000000002")
                .rollNumber("22CS002")
                .hostelBlock("Block B")
                .roomNumber("B-202")
                .department("IT")
                .yearOfStudy(2)
                .status("ACTIVE")
                .build();

        authStudentA = new UsernamePasswordAuthenticationToken("student_a", null,
                List.of(new SimpleGrantedAuthority("ROLE_STUDENT")));
        authStudentB = new UsernamePasswordAuthenticationToken("student_b", null,
                List.of(new SimpleGrantedAuthority("ROLE_STUDENT")));
        authWarden = new UsernamePasswordAuthenticationToken("warden", null,
                List.of(new SimpleGrantedAuthority("ROLE_WARDEN")));
        authAdmin = new UsernamePasswordAuthenticationToken("admin", null,
                List.of(new SimpleGrantedAuthority("ROLE_ADMIN")));

        attA = Attendance.builder().id("attA1").studentId(studentAId).studentName("Alice Student")
                .attendanceDate(LocalDate.of(2026, 12, 20)).status("PRESENT").build();
        attB = Attendance.builder().id("attB1").studentId(studentBId).studentName("Bob Student")
                .attendanceDate(LocalDate.of(2026, 12, 20)).status("ABSENT").build();

        leaveA = LeaveRequest.builder().id("leaveA1").studentId(studentAId).studentName("Alice Student")
                .roomNumber("A-101").startDate(LocalDate.of(2026, 12, 25)).endDate(LocalDate.of(2026, 12, 27))
                .reason("Family event").status("PENDING").createdAt(LocalDateTime.now()).build();
        leaveB = LeaveRequest.builder().id("leaveB1").studentId(studentBId).studentName("Bob Student")
                .roomNumber("B-202").startDate(LocalDate.of(2026, 12, 28)).endDate(LocalDate.of(2026, 12, 29))
                .reason("Medical").status("APPROVED").createdAt(LocalDateTime.now()).build();

        complaintA = Complaint.builder().id("compA1").studentId(studentAId).studentName("Alice Student")
                .roomNumber("A-101").title("Fan issue").category("Electrical").priority("HIGH").status("PENDING")
                .createdAt(LocalDateTime.now()).build();
        complaintB = Complaint.builder().id("compB1").studentId(studentBId).studentName("Bob Student")
                .roomNumber("B-202").title("Tap leak").category("Plumbing").priority("LOW").status("RESOLVED")
                .createdAt(LocalDateTime.now()).build();

        visitorA = Visitor.builder().id("visA1").studentId(studentAId).studentName("Alice Student")
                .roomNumber("A-101").visitorName("Alice Parent").status("PENDING").inTime(LocalDateTime.now()).build();
        visitorB = Visitor.builder().id("visB1").studentId(studentBId).studentName("Bob Student")
                .roomNumber("B-202").visitorName("Bob Parent").status("APPROVED").inTime(LocalDateTime.now()).build();

        when(userRepository.findByUsername("student_a")).thenReturn(Optional.of(userA));
        when(userRepository.findByUsername("student_b")).thenReturn(Optional.of(userB));
        when(studentRepository.findByUserId(numA)).thenReturn(Optional.of(studentA));
        when(studentRepository.findByUserId(numB)).thenReturn(Optional.of(studentB));
        when(studentRepository.findById(studentAId)).thenReturn(Optional.of(studentA));
        when(studentRepository.findById(studentBId)).thenReturn(Optional.of(studentB));

        when(attendanceRepository.findByStudentIdIn(anyCollection())).thenAnswer(inv -> {
            Collection<String> ids = inv.getArgument(0);
            List<Attendance> res = new ArrayList<>();
            if (ids.contains(studentAId)) res.add(attA);
            if (ids.contains(studentBId)) res.add(attB);
            return res;
        });
        when(attendanceRepository.findAll()).thenReturn(List.of(attA, attB));

        when(leaveRequestRepository.findByStudentIdIn(anyCollection())).thenAnswer(inv -> {
            Collection<String> ids = inv.getArgument(0);
            List<LeaveRequest> res = new ArrayList<>();
            if (ids.contains(studentAId)) res.add(leaveA);
            if (ids.contains(studentBId)) res.add(leaveB);
            return res;
        });
        when(leaveRequestRepository.findById("leaveB1")).thenReturn(Optional.of(leaveB));
        when(leaveRequestRepository.findAll()).thenReturn(List.of(leaveA, leaveB));

        when(complaintRepository.findByStudentIdIn(anyCollection())).thenAnswer(inv -> {
            Collection<String> ids = inv.getArgument(0);
            List<Complaint> res = new ArrayList<>();
            if (ids.contains(studentAId)) res.add(complaintA);
            if (ids.contains(studentBId)) res.add(complaintB);
            return res;
        });
        when(complaintRepository.findById("compB1")).thenReturn(Optional.of(complaintB));
        when(complaintRepository.findAll()).thenReturn(List.of(complaintA, complaintB));

        when(visitorRepository.findByStudentIdIn(anyCollection())).thenAnswer(inv -> {
            Collection<String> ids = inv.getArgument(0);
            List<Visitor> res = new ArrayList<>();
            if (ids.contains(studentAId)) res.add(visitorA);
            if (ids.contains(studentBId)) res.add(visitorB);
            return res;
        });
        when(visitorRepository.findAll()).thenReturn(List.of(visitorA, visitorB));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void studentASeesOnlyOwnDataAndStudentBSeesOnlyOwnData() {
        // Student A
        SecurityContextHolder.getContext().setAuthentication(authStudentA);
        List<AttendanceDto> attListA = hostelService.getAttendanceForAuthenticatedStudent("student_a");
        assertEquals(1, attListA.size());
        assertEquals("Alice Student", attListA.get(0).getStudentName());

        List<LeaveRequestDto> leaveListA = hostelService.getLeaveRequestsForAuthenticatedStudent("student_a");
        assertEquals(1, leaveListA.size());
        assertEquals("leaveA1", leaveListA.get(0).getId());

        List<ComplaintDto> compListA = hostelService.getComplaintsForAuthenticatedStudent("student_a");
        assertEquals(1, compListA.size());
        assertEquals("compA1", compListA.get(0).getId());

        List<VisitorLog> visListA = hostelService.getVisitorLogsForAuthenticatedStudent("student_a");
        assertEquals(1, visListA.size());
        assertEquals("Alice Parent", visListA.get(0).getVisitorName());

        DashboardMetricsDto dashA = hostelService.getStudentDashboard("student_a");
        assertEquals(1L, dashA.getPendingComplaints());
        assertEquals(1L, dashA.getPendingLeaveRequests());
        assertEquals(1L, dashA.getActiveVisitors());
        assertEquals(100.0, dashA.getTodayAttendanceRate());

        // Student B
        SecurityContextHolder.getContext().setAuthentication(authStudentB);
        List<AttendanceDto> attListB = hostelService.getAttendanceForAuthenticatedStudent("student_b");
        assertEquals(1, attListB.size());
        assertEquals("Bob Student", attListB.get(0).getStudentName());

        List<LeaveRequestDto> leaveListB = hostelService.getLeaveRequestsForAuthenticatedStudent("student_b");
        assertEquals(1, leaveListB.size());
        assertEquals("leaveB1", leaveListB.get(0).getId());

        List<ComplaintDto> compListB = hostelService.getComplaintsForAuthenticatedStudent("student_b");
        assertEquals(1, compListB.size());
        assertEquals("compB1", compListB.get(0).getId());

        DashboardMetricsDto dashB = hostelService.getStudentDashboard("student_b");
        assertEquals(0L, dashB.getPendingComplaints()); // compB1 is RESOLVED
        assertEquals(0L, dashB.getPendingLeaveRequests()); // leaveB1 is APPROVED
        assertEquals(0.0, dashB.getTodayAttendanceRate()); // attB1 is ABSENT
    }

    @Test
    void emptyStudentRecordsReturnEmptyInsteadOfOtherStudentsData() {
        User emptyUser = User.builder()
                .id("6b2a1888f24acf3758816903")
                .username("student_empty")
                .email("empty@hostel.edu")
                .fullName("Empty Student")
                .build();
        when(userRepository.findByUsername("student_empty")).thenReturn(Optional.of(emptyUser));
        when(studentRepository.findByUserId((long) Math.abs("6b2a1888f24acf3758816903".hashCode()))).thenReturn(Optional.empty());
        when(studentRepository.findByEmailIgnoreCase("empty@hostel.edu")).thenReturn(Optional.empty());

        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("student_empty", null, List.of(new SimpleGrantedAuthority("ROLE_STUDENT"))));

        assertTrue(hostelService.getAttendanceForAuthenticatedStudent("student_empty").isEmpty());
        assertTrue(hostelService.getLeaveRequestsForAuthenticatedStudent("student_empty").isEmpty());
        assertTrue(hostelService.getComplaintsForAuthenticatedStudent("student_empty").isEmpty());
        assertTrue(hostelService.getVisitorLogsForAuthenticatedStudent("student_empty").isEmpty());
        assertTrue(hostelService.getLeaveRequestsByStudent(999999L).isEmpty());
        assertTrue(hostelService.getComplaintsByStudent(999999L).isEmpty());

        DashboardMetricsDto dash = hostelService.getStudentDashboard("student_empty");
        assertEquals(0L, dash.getPendingComplaints());
        assertEquals(0L, dash.getPendingLeaveRequests());
        assertEquals(0.0, dash.getTodayAttendanceRate());
    }

    @Test
    void studentCannotCreateRecordForAnotherStudent() {
        SecurityContextHolder.getContext().setAuthentication(authStudentA);
        when(leaveRequestRepository.save(any(LeaveRequest.class))).thenAnswer(inv -> inv.getArgument(0));
        when(complaintRepository.save(any(Complaint.class))).thenAnswer(inv -> inv.getArgument(0));
        when(visitorRepository.save(any(Visitor.class))).thenAnswer(inv -> inv.getArgument(0));

        // Attempt to forge Student B's ID in LeaveRequest
        LeaveRequestDto forgedLeave = LeaveRequestDto.builder()
                .studentId(studentB.getId())
                .studentName("Bob Student")
                .startDate(LocalDate.of(2026, 12, 26))
                .endDate(LocalDate.of(2026, 12, 27))
                .reason("Forged")
                .build();
        LeaveRequestDto savedLeave = hostelService.applyLeave(forgedLeave);
        assertEquals(studentA.getId(), savedLeave.getStudentId());
        assertEquals("Alice Student", savedLeave.getStudentName());

        // Attempt to forge Student B's ID in Complaint
        ComplaintDto forgedComplaint = ComplaintDto.builder()
                .studentId(studentB.getId())
                .studentName("Bob Student")
                .title("Forged complaint")
                .description("Test")
                .build();
        ComplaintDto savedComp = hostelService.createComplaint(forgedComplaint);
        assertEquals(studentA.getId(), savedComp.getStudentId());
        assertEquals("Alice Student", savedComp.getStudentName());

        // Attempt to forge Student B's ID in Visitor
        Visitor forgedVisitor = Visitor.builder()
                .studentId(studentB.getId())
                .studentName("Bob Student")
                .visitorName("Evil Visitor")
                .build();
        Visitor savedVisitor = hostelService.registerVisitor(forgedVisitor);
        assertEquals(studentA.getId(), savedVisitor.getStudentId());
        assertEquals("Alice Student", savedVisitor.getStudentName());
    }

    @Test
    void studentCannotAccessAnotherStudentViaUrlParameterReturns403() throws Exception {
        MockMvc mockMvc = MockMvcBuilders.standaloneSetup(
                new AttendanceController(hostelService),
                new LeaveRequestController(hostelService),
                new ComplaintController(hostelService),
                new VisitorController(hostelService),
                new StudentController(hostelService)
        ).setControllerAdvice(new GlobalExceptionHandler()).build();

        SecurityContextHolder.getContext().setAuthentication(authStudentA);

        // Accessing Student B's endpoints must return 403 Forbidden
        mockMvc.perform(get("/api/v1/attendance/student/" + studentB.getId()).principal(authStudentA))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/leave-requests/student/" + studentB.getId()).principal(authStudentA))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/complaints/student/" + studentB.getId()).principal(authStudentA))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/visitors/student/" + studentB.getId()).principal(authStudentA))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/students/" + studentB.getId()).principal(authStudentA))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/complaints/compB1").principal(authStudentA))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/v1/leave-requests/leaveB1").principal(authStudentA))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/v1/complaints/compB1/feedback?rating=5&comment=x").principal(authStudentA))
                .andExpect(status().isForbidden());
        mockMvc.perform(put("/api/v1/students/" + studentB.getId())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"fullName\":\"Hacked\"}")
                        .principal(authStudentA))
                .andExpect(status().isForbidden());

        // Accessing own via /me succeeds
        mockMvc.perform(get("/api/v1/attendance/student/me").principal(authStudentA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].studentName").value("Alice Student"));
        mockMvc.perform(get("/api/v1/leave-requests/student/me").principal(authStudentA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].id").value("leaveA1"));
        mockMvc.perform(get("/api/v1/complaints/student/me").principal(authStudentA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].id").value("compA1"));
        mockMvc.perform(get("/api/v1/visitors/student/me").principal(authStudentA))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].visitorName").value("Alice Parent"));
    }

    @Test
    void adminAndWardenCanStillAccessAllStudentRecords() {
        SecurityContextHolder.getContext().setAuthentication(authWarden);
        assertEquals(2, hostelService.getAllLeaveRequests().size());
        assertEquals(2, hostelService.getAllComplaints().size());
        assertEquals(2, hostelService.getAllAttendance().size());
        assertEquals(2, hostelService.getVisitorLogs().size());

        SecurityContextHolder.getContext().setAuthentication(authAdmin);
        assertEquals(2, hostelService.getAllLeaveRequests().size());
        assertEquals(2, hostelService.getAllComplaints().size());
        assertEquals(2, hostelService.getAllAttendance().size());
        assertEquals(2, hostelService.getVisitorLogs().size());
    }
}
