package com.hostel.auth.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@Entity
@Table(name = "REFRESH_TOKENS", indexes = {
    @Index(name = "IDX_REFRESH_TOKEN", columnList = "token"),
    @Index(name = "IDX_REFRESH_USER", columnList = "username")
})
public class RefreshToken {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String username;

    @Column(nullable = false, length = 512)
    private String token;

    @Column(nullable = false)
    private Instant expiryDate;

    private boolean revoked;
}
