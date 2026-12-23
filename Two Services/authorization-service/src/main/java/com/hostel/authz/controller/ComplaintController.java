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
@RequestMapping("/api/v1/complaints")
@Tag(name = "Complaint Management", description = "Endpoints for student complaint filing and resolution")
public class ComplaintController {

    private final HostelManagementService hostelService;

    public ComplaintController(HostelManagementService hostelService) {
        this.hostelService = hostelService;
    }

    @PostMapping
    @PreAuthorize("hasRole('STUDENT')")
    @Operation(summary = "Lodge Complaint", description = "Submits a new complaint.")
    public ResponseEntity<ApiResponse<ComplaintDto>> createComplaint(@Valid @RequestBody ComplaintDto dto, Authentication authentication) {
        if (authentication != null) {
            dto.setStudentId(null);
            dto.setStudentName(null);
        }
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success("Complaint filed successfully", hostelService.createComplaint(dto)));
    }

    @PutMapping("/{id}/status")
    @PreAuthorize("hasAnyRole('ADMIN', 'WARDEN')")
    @Operation(summary = "Update Complaint Status", description = "Updates complaint status (IN_PROGRESS, RESOLVED, REJECTED).")
    public ResponseEntity<ApiResponse<ComplaintDto>> updateComplaintStatus(@PathVariable("id") String id, @RequestParam("status") String status) {
        return ResponseEntity.ok(ApiResponse.success("Complaint status updated", hostelService.updateComplaintStatus(id, status)));
    }

    @PostMapping("/{id}/feedback")
    @PreAuthorize("hasRole('STUDENT')")
    @Operation(summary = "Submit Complaint Feedback", description = "Submits rating and feedback for a resolved complaint.")
    public ResponseEntity<ApiResponse<ComplaintDto>> submitComplaintFeedback(
            @PathVariable("id") String id, @RequestParam("rating") Integer rating, @RequestParam(value = "comment", required = false) String comment, Authentication authentication) {
        if (authentication != null && isStudentOnly(authentication)) {
            ComplaintDto complaint = hostelService.getComplaintById(id);
            String recordStudentId = complaint != null && complaint.getStudentId() != null ? String.valueOf(complaint.getStudentId()) : null;
            if (!hostelService.isStudentOwnerOfRecord(authentication.getName(), recordStudentId)) {
                return ResponseEntity.status(HttpStatus.FORBIDDEN)
                        .body(ApiResponse.error("Access denied: You can only submit feedback for your own complaints"));
            }
        }
        return ResponseEntity.ok(ApiResponse.success("Complaint feedback submitted", hostelService.submitComplaintFeedback(id, rating, comment)));
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAnyRole('ADMIN', 'WARDEN', 'STUDENT')")
    @Operation(summary = "Get Complaint by ID", description = "Retrieves complaint details.")
    public ResponseEntity<ApiResponse<ComplaintDto>> getComplaintById(@PathVariable("id") String id, Authentication authentication) {
        ComplaintDto complaint = hostelService.getComplaintById(id);
        if (authentication != null && isStudentOnly(authentication)) {
            String recordStudentId = complaint != null && complaint.getStudentId() != null ? String.valueOf(complaint.getStudentId()) : null;
            if (!hostelService.isStudentOwnerOfRecord(authentication.getName(), recordStudentId)) {
                return ResponseEntity.status(HttpStatus.FORBIDDEN)
                        .body(ApiResponse.error("Access denied: You can only view your own complaints"));
            }
        }
        return ResponseEntity.ok(ApiResponse.success("Complaint details retrieved", complaint));
    }

    @GetMapping("/student/{studentId}")
    @PreAuthorize("hasAnyRole('ADMIN', 'WARDEN', 'STUDENT')")
    @Operation(summary = "Get Complaints by Student ID", description = "Retrieves complaints filed by a student.")
    public ResponseEntity<ApiResponse<List<ComplaintDto>>> getComplaintsByStudent(@PathVariable("studentId") String studentId, Authentication authentication) {
        if (authentication != null && isStudentOnly(authentication)) {
            hostelService.assertStudentOwnsIdentifier(authentication.getName(), studentId);
            return ResponseEntity.ok(ApiResponse.success("Student complaints retrieved", hostelService.getComplaintsForAuthenticatedStudent(authentication.getName())));
        }
        return ResponseEntity.ok(ApiResponse.success("Student complaints retrieved", hostelService.getComplaintsByStudentId(studentId)));
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('ADMIN', 'WARDEN', 'STUDENT')")
    @Operation(summary = "Get All Complaints", description = "Retrieves complaints across blocks (supports optional page and size query params).")
    public ResponseEntity<ApiResponse<List<ComplaintDto>>> getAllComplaints(
            Authentication authentication,
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "size", required = false) Integer size) {
        if (authentication != null && isStudentOnly(authentication)) {
            return ResponseEntity.ok(ApiResponse.success("Complaints retrieved", hostelService.getComplaintsForAuthenticatedStudent(authentication.getName())));
        }
        return ResponseEntity.ok(ApiResponse.success("All complaints retrieved", hostelService.getAllComplaints(page, size)));
    }

    private boolean isStudentOnly(Authentication authentication) {
        return authentication.getAuthorities().stream().anyMatch(a -> a.getAuthority().equals("ROLE_STUDENT")) &&
               authentication.getAuthorities().stream().noneMatch(a -> a.getAuthority().equals("ROLE_ADMIN") || a.getAuthority().equals("ROLE_WARDEN"));
    }
}
