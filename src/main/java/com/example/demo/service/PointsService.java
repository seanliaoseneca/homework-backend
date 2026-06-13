package com.example.demo.service;

import com.example.demo.domain.UserPointRecord;
import com.example.demo.dto.AddPointsRequest;
import com.example.demo.dto.LeaderboardEntry;
import com.example.demo.dto.PointsTotalResponse;
import com.example.demo.dto.UpdateReasonRequest;

import java.util.List;

public interface PointsService {

    UserPointRecord addPoints(AddPointsRequest request);

    PointsTotalResponse getTotalPoints(String userId);

    List<LeaderboardEntry> getLeaderboard();

    void updateReason(Long id, UpdateReasonRequest request);

    void deleteUserPoints(String userId);
}
