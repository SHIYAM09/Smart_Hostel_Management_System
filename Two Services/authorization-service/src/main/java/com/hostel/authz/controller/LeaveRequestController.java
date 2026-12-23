package com.hostel.authz.controller;

import com.hostel.authz.dto.*;
import com.hostel.authz.service.HostelManagementService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping({"/api/v1/leave-requests", "/api/v1/leave"})
@Tag(name = "Leave Request Management", description = "Endpoints for student leave applications and approvals")
public class LeaveRequestController {

    private final HostelManagementService hostelService;

    public LeaveRequestController(HostelManagementService hostelService) {
        this.hostelService = hostelService;
    }

    @PostMapping
    @PreAuthorize("hasRole('STUDENT')")
    @Operation(summary = "Apply for Leave", description = "Submits a new leave request for warden approval.")
    public ResponseEntity<ApiResponse<LeaveRequestDto>> applyLeave(@Valid @RequestBody LeaveRequestDto dto, Authentication authentication) {
        if (authentication != null) {
            dto.setStudentId(null);
            dto.setStudentName(null);
        }
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success("Leave application submitted successfully", hostelService.applyLeave(dto)));
    }

    @PutMapping({"/{id}/status", "/status/{id}"})
    @PreAuthorize("hasAnyRole('ADMIN', 'WARDEN')")
    @Operation(summary = "Approve or Reject Leave", description = "Updates leave request status (APPROVED / REJECTED) with remarks.")
    public ResponseEntity<ApiResponse<LeaveRequestDto>> updateLeaveStatus(
            @PathVariable("id") String id, @RequestParam("status") String status, @RequestParam(value = "remarks", required = false) String remarks) {
        return ResponseEntity.ok(ApiResponse.success("Leave status updated", hostelService.updateLeaveStatus(id, status, remarks)));
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('ADMIN', 'WARDEN', 'STUDENT')")
    @Operation(summary = "Get Leave Request by ID", description = "Retrieves a single leave request with ownership verification.")
    public ResponseEntity<ApiResponse<LeaveRequestDto>> getLeaveRequestById(@PathVariable("id") String id, Authentication authentication) {
        LeaveRequestDto leave = hostelService.getLeaveRequestById(id);
        if (authentication != null && isStudentOnly(authentication)) {
            String recordStudentId = leave.getStudentId() != null ? String.valueOf(leave.getStudentId()) : null;
            if (!hostelService.isStudentOwnerOfRecord(authentication.getName(), recordStudentId)) {
                return ResponseEntity.status(HttpStatus.FORBIDDEN)
                        .body(ApiResponse.error("Access denied: You can only view your own leave requests"));
            }
        }
        return ResponseEntity.ok(ApiResponse.success("Leave request retrieved", leave));
    }

    @GetMapping("/student/{studentId}")
    @PreAuthorize("hasAnyRole('ADMIN', 'WARDEN', 'STUDENT')")
    @Operation(summary = "Get Leave Requests by Student", description = "Retrieves leave requests for a specific student.")
    public ResponseEntity<ApiResponse<List<LeaveRequestDto>>> getLeaveRequestsByStudent(@PathVariable("studentId") String studentId, Authentication authentication) {
        if (authentication != null && isStudentOnly(authentication)) {
            hostelService.assertStudentOwnsIdentifier(authentication.getName(), studentId);
            return ResponseEntity.ok(ApiResponse.success("Student leave requests retrieved", hostelService.getLeaveRequestsForAuthenticatedStudent(authentication.getName())));
        }
        return ResponseEntity.ok(ApiResponse.success("Student leave requests retrieved", hostelService.getLeaveRequestsByStudentId(studentId)));
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('ADMIN', 'WARDEN', 'STUDENT')")
    @Operation(summary = "Get All Leave Requests", description = "Retrieves student leave applications (supports optional page and size query params).")
    public ResponseEntity<ApiResponse<List<LeaveRequestDto>>> getAllLeaveRequests(
            Authentication authentication,
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "size", required = false) Integer size) {
        if (authentication != null && isStudentOnly(authentication)) {
            return ResponseEntity.ok(ApiResponse.success("Leave requests retrieved", hostelService.getLeaveRequestsForAuthenticatedStudent(authentication.getName())));
        }
        return ResponseEntity.ok(ApiResponse.success("All leave requests retrieved", hostelService.getAllLeaveRequests(page, size)));
    }

    private boolean isStudentOnly(Authentication authentication) {
        return authentication.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals("ROLE_STUDENT")) &&
               authentication.getAuthorities().stream().noneMatch(a -> a.getAuthority().equals("ROLE_ADMIN") || a.getAuthority().equals("ROLE_WARDEN"));
    }
}
