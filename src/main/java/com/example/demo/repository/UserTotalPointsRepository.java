package com.example.demo.repository;

import com.example.demo.domain.UserTotalPoints;
import org.springframework.data.jpa.repository.JpaRepository;

public interface UserTotalPointsRepository extends JpaRepository<UserTotalPoints, String> {
}
