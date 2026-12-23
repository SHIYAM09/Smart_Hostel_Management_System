package com.hostel.auth.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.Set;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class AuthResponse {

    private String token;
    private String accessToken;
    private String refreshToken;
    private String tokenType;
    private String type;
    private Long id;
    private Long userId;
    private Long oracleUserId;
    private String studentId;
    private String username;
    private String email;
    private String fullName;
    private String phone;
    private String role;
    private Set<String> roles;
    private String createdBy;
    private String profileStatus;
    private String rollNumber;
    private String department;
    private Integer yearOfStudy;
    private String roomNumber;
    private String hostelBlock;
    private Boolean profileMissing;
    private String studentProfileError;
}
