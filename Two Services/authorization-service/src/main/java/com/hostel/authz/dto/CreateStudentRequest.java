package com.hostel.authz.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CreateStudentRequest {

    private Long oracleUserId;
    private Long userId;
    private String authUserId;

    @NotBlank(message = "Roll number is required")
    private String rollNumber;

    @NotBlank(message = "Full name is required")
    private String fullName;

    private String email;
    private String phone;
    private String username;
    private String password;
    private String department;

    @Positive(message = "Year of study must be a positive number")
    private Integer yearOfStudy;

    private String hostelBlock;
    private String roomNumber;
    private String status;
}
