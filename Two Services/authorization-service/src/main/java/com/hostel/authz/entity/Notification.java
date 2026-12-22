package com.hostel.authz.entity;

import lombok.*;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.LocalDateTime;

@Data
@NoArgsConstructor
@AllArgsConstructor
@Builder
@Document(collection = "notifications")
public class Notification {

    @Id
    private String id;

    @Indexed
    private String userId;
    private String title;
    private String message;
    private String type; // info, warning, success, error
    @Indexed
    private String forRole; // student, warden, admin, all
    private Boolean read;
    @Indexed
    private LocalDateTime createdAt;
}
