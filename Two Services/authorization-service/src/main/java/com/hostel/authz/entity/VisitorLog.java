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
    @CompoundIndex(name = "visitorlog_student_date_idx", def = "{'studentId': 1, 'logDate': -1}")
})
@Document(collection = "visitor_logs")
public class VisitorLog {

    @Id
    private String id;

    private String visitorId;
    private String visitorName;
    private String studentId;
    private String studentName;
    private String roomNumber;
    private String relation;
    private String phone;
    private String purpose;
    private String checkInTime;
    private String checkOutTime;
    private LocalDate logDate;
    private String status;
    private String riskLevel;
    private Boolean idVerified;
    private LocalDateTime createdAt;
}
