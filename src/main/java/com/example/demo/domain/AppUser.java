package com.example.demo.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

/**
 * Registry of users permitted to accumulate points. This service does NOT manage
 * the user lifecycle — provisioning is out of scope and handled upstream (here:
 * seeded in init.sql). The registry is the single authority on "does this user
 * exist", consulted only on the write path (POST /points) so a typo'd userId is
 * rejected with 404 instead of silently creating an orphan balance. See HELP.md.
 */
@Entity
@Table(name = "app_user")
@Getter
@Setter
@NoArgsConstructor
public class AppUser {

    @Id
    @Column(name = "user_id", length = 64)
    private String userId;

    @Column(name = "created_at", updatable = false)
    private LocalDateTime createdAt;

    public AppUser(String userId) {
        this.userId = userId;
    }
}
