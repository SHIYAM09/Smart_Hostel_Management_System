package com.hostel.auth.entity;

import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDateTime;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@Entity
@Table(name = "JWT_BLACKLIST", indexes = {
    @Index(name = "IDX_JWT_BLACKLIST_TOKEN", columnList = "token")
})
public class JwtBlacklist {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(length = 512)
    private String token;

    private String username;
    private String reason;
    private LocalDateTime blacklistedAt;
}
