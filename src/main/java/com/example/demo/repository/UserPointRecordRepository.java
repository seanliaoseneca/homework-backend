package com.example.demo.repository;

import com.example.demo.domain.UserPointRecord;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface UserPointRecordRepository extends JpaRepository<UserPointRecord, Long> {

    @Modifying
    @Query("DELETE FROM UserPointRecord r WHERE r.userId = :userId")
    void deleteByUserId(@Param("userId") String userId);
}
