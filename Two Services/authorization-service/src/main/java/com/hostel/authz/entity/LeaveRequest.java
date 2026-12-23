package com.hostel.authz.entity;

import lombok.*;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.CompoundIndexes;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.LocalDate;
import java.time.LocalDateTime;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@CompoundIndexes({
    @CompoundIndex(name = "leave_student_status_idx", def = "{'studentId': 1, 'status': 1, 'createdAt': -1}"),
    @CompoundIndex(name = "leave_status_created_idx", def = "{'status': 1, 'createdAt': -1}")
})
@Document(collection = "leave_requests")
public class LeaveRequest {

    @Id
    private String id;

    @Indexed
    private String studentId;
    private String studentName;
    private String roomNumber;
    private LocalDate startDate;
    private LocalDate endDate;
    private String reason;
    @Indexed
    private String status; // PENDING, APPROVED, REJECTED
    private String wardenRemarks;
    private LocalDateTime createdAt;
    private LocalDateTime reviewedAt;
}
