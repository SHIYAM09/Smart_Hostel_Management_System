package com.hostel.auth.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@Entity
@Table(name = "USER_SESSIONS", indexes = {
    @Index(name = "IDX_USER_SESSIONS_USER", columnList = "username"),
    @Index(name = "IDX_USER_SESSIONS_TOKEN", columnList = "token")
})
public class UserSession {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private String username;

    @Column(length = 512)
    private String token;

    private String ipAddress;
    private String userAgent;
    private LocalDateTime loginTime;
    private LocalDateTime lastAccessedTime;
    private boolean active;
}
