package com.example.demo.repository;

import com.example.demo.domain.AppUser;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Read access to the user registry. Existence ({@code existsById}) is the only
 * operation used at runtime — rows are seeded, not created via the API.
 */
public interface AppUserRepository extends JpaRepository<AppUser, String> {
}
