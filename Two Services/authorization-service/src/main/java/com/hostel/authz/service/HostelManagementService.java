package com.hostel.authz.service;

import com.hostel.authz.dto.*;
import com.hostel.authz.entity.*;

import java.time.LocalDate;
import java.util.List;

public interface HostelManagementService {

    // Students
    StudentDto createStudent(CreateStudentRequest request);
    StudentDto createOrLinkStudentFromAuth(CreateStudentRequest request);
    StudentDto getStudentByOracleUserId(Long oracleUserId);
    StudentDto updateStudent(String id, StudentDto dto);
    StudentDto updateMyProfile(String username, StudentDto dto);
    void deleteStudent(String id);
    StudentDto getStudentById(String id);
    StudentDto getStudentByUsername(String username);
    StudentDto getMyStudentProfile(String username);
    List<StudentDto> getAllStudents();
    List<StudentDto> getAllStudents(Integer page, Integer size);
    List<StudentDto> searchStudents(String query);
    void assertStudentOwnsIdentifier(String username, String requestedIdentifier);
    boolean isStudentOwnerOfRecord(String username, String recordStudentId);

    // Wardens
    WardenDto createWarden(WardenDto dto);
    WardenDto updateWarden(String id, WardenDto dto);
    void deleteWarden(String id);
    WardenDto getWardenById(String id);
    List<WardenDto> getAllWardens();

    // Admins
    AdminDto createAdmin(AdminDto dto);
    AdminDto updateAdmin(String id, AdminDto dto);
    AdminDto getAdminById(Long id);
    List<AdminDto> getAllAdmins();

    // Rooms & Allocations
    RoomDto createRoom(RoomDto dto);
    RoomDto updateRoom(Long id, RoomDto dto);
    void deleteRoom(Long id);
    RoomDto getRoomById(Long id);
    List<RoomDto> getAllRooms();
    RoomAllocation allocateRoom(Long studentId, Long roomId);
    void vacateRoom(Long allocationId);
    List<RoomAllocation> getAllAllocations();

    // Attendance
    AttendanceDto markAttendance(AttendanceDto dto);
    List<AttendanceDto> getAttendanceByDate(LocalDate date);
    List<AttendanceDto> getAttendanceByDateForStudent(String username, LocalDate date);
    List<AttendanceDto> getAttendanceByStudent(Long studentId);
    List<AttendanceDto> getAttendanceByStudentId(String studentId);
    List<AttendanceDto> getAttendanceForAuthenticatedStudent(String username);
    List<AttendanceDto> getAttendanceByMonth(Long studentId, int year, int month);
    List<AttendanceDto> getAttendanceByMonthForStudent(String username, int year, int month);
    List<AttendanceDto> markBulkAttendance(List<AttendanceDto> dtoList);
    List<AttendanceDto> getAllAttendance();

    // Complaints
    ComplaintDto createComplaint(ComplaintDto dto);
    ComplaintDto updateComplaintStatus(String complaintId, String status);
    ComplaintDto submitComplaintFeedback(String complaintId, Integer rating, String comment);
    ComplaintDto getComplaintById(String complaintId);
    List<ComplaintDto> getComplaintsByStudent(Long studentId);
    List<ComplaintDto> getComplaintsByStudentId(String studentId);
    List<ComplaintDto> getComplaintsForAuthenticatedStudent(String username);
    List<ComplaintDto> getAllComplaints();
    List<ComplaintDto> getAllComplaints(Integer page, Integer size);

    // Feedback
    Feedback createFeedback(Feedback feedback);
    List<Feedback> getAllFeedbacks();
    Feedback getFeedbackById(Long id);
    Feedback getFeedbackById(String id);
    List<Feedback> getFeedbacksByStudent(Long studentId);
    List<Feedback> getFeedbacksByStudentId(String studentId);
    List<Feedback> getFeedbacksForAuthenticatedStudent(String username);

    // Visitors
    Visitor registerVisitor(Visitor visitor);
    VisitorLog logVisitorEntry(VisitorLog visitorLog);
    VisitorLog checkOutVisitor(String logId);
    List<VisitorLog> getVisitorLogs();
    List<VisitorLog> getVisitorLogsByStudent(String studentId);
    List<VisitorLog> getVisitorLogsForAuthenticatedStudent(String username);

    // Leave Requests
    LeaveRequestDto applyLeave(LeaveRequestDto dto);
    LeaveRequestDto updateLeaveStatus(String leaveId, String status, String remarks);
    LeaveRequestDto getLeaveRequestById(String leaveId);
    List<LeaveRequestDto> getLeaveRequestsByStudent(Long studentId);
    List<LeaveRequestDto> getLeaveRequestsByStudentId(String studentId);
    List<LeaveRequestDto> getLeaveRequestsForAuthenticatedStudent(String username);
    List<LeaveRequestDto> getAllLeaveRequests();
    List<LeaveRequestDto> getAllLeaveRequests(Integer page, Integer size);

    // Mess Management
    MessMenu createOrUpdateMessMenu(MessMenu messMenu);
    MessMenu getMessMenuByDay(String dayOfWeek);
    List<MessMenu> getAllMessMenus();
    MessFeedback submitMessFeedback(MessFeedback feedback);
    List<MessFeedback> getAllMessFeedback();
    List<MessFeedback> getMessFeedbackForAuthenticatedStudent(String username);
    FoodWastage recordFoodWastage(FoodWastage wastage);
    List<FoodWastage> getFoodWastageLogs();

    // Resources Management
    ResourceItem createResource(ResourceItem resource);
    ResourceItem updateResource(Long id, ResourceItem resource);
    void deleteResource(Long id);
    List<ResourceItem> getAllResources();

    // Utility Monitoring
    UtilityMonitoring recordUtility(UtilityMonitoring utility);
    List<UtilityMonitoring> getAllUtilityLogs();

    // Notifications
    Notification createNotification(Notification notification);
    List<Notification> getNotificationsForUser(Long userId);
    List<Notification> getAllNotifications();
    void markNotificationAsRead(String id);
    void deleteNotification(String id);
    void deleteAllNotifications();

    // Hostel Blocks Management
    List<HostelBlock> getAllHostelBlocks();
    HostelBlock createHostelBlock(HostelBlock block);
    HostelBlock updateHostelBlock(String id, HostelBlock block);
    void deleteHostelBlock(String id);

    // Dashboards & AI Analytics
    DashboardMetricsDto getStudentDashboard(String username);
    DashboardMetricsDto getWardenDashboard(String username);
    DashboardMetricsDto getAdminDashboard(String username);
    AISafetyAnalyticsDto getAISafetyAnalytics(org.springframework.security.core.Authentication auth);
}
