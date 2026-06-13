package com.example.demo.repository;

import com.example.demo.domain.UserTotalPoints;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UserTotalPointsRepository extends JpaRepository<UserTotalPoints, String> {

    /**
     * Atomically add {@code amount} to a user's running total, inserting the row
     * on first use. The addition happens inside the database (not read-modify-write
     * in Java), so concurrent calls for the same user cannot lose an update.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(value = "INSERT INTO user_total_points (user_id, total_points, updated_at) "
            + "VALUES (:userId, :amount, NOW()) "
            + "ON DUPLICATE KEY UPDATE total_points = total_points + :amount, updated_at = NOW()",
            nativeQuery = true)
    void upsertAddPoints(@Param("userId") String userId, @Param("amount") long amount);
}
