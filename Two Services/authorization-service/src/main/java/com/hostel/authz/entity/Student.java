package com.hostel.authz.entity;

import lombok.*;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@Document(collection = "students")
public class Student {

    @Id
    private String id;

    @Indexed
    private Long oracleUserId;
    @Indexed
    private String authUserId;
    @Indexed
    private Long userId;
    private String fullName;
    @Indexed
    private String rollNumber;
    private String department;
    private Integer yearOfStudy;
    private String hostelBlock;
    private String roomNumber;
    private String phone;
    @Indexed
    private String email;
    private String status;
    private String createdBy;
    private Integer absenceStreak;
}
