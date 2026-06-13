package com.example.demo.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

@Entity
@Table(name = "user_total_points")
@Getter
@Setter
@NoArgsConstructor
public class UserTotalPoints {

    @Id
    @Column(name = "user_id", length = 64)
    private String userId;

    @Column(name = "total_points", nullable = false)
    private Long totalPoints = 0L;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    @PrePersist
    @PreUpdate
    void preUpdate() {
        updatedAt = LocalDateTime.now();
    }

    public UserTotalPoints(String userId, Long totalPoints) {
        this.userId = userId;
        this.totalPoints = totalPoints;
    }
}
