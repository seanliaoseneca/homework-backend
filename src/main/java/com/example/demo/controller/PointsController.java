package com.example.demo.controller;

import com.example.demo.domain.UserPointRecord;
import com.example.demo.dto.AddPointsRequest;
import com.example.demo.dto.LeaderboardEntry;
import com.example.demo.dto.PointsTotalResponse;
import com.example.demo.dto.UpdateReasonRequest;
import com.example.demo.service.PointsService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/points")
@RequiredArgsConstructor
public class PointsController {

    private final PointsService pointsService;

    @PostMapping
    public ResponseEntity<UserPointRecord> addPoints(@Valid @RequestBody AddPointsRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(pointsService.addPoints(request));
    }

    // NOTE: /leaderboard must be declared before /{userId} so the literal path wins
    @GetMapping("/leaderboard")
    public ResponseEntity<List<LeaderboardEntry>> getLeaderboard() {
        return ResponseEntity.ok(pointsService.getLeaderboard());
    }

    @GetMapping("/{userId}")
    public ResponseEntity<PointsTotalResponse> getTotalPoints(@PathVariable String userId) {
        return ResponseEntity.ok(pointsService.getTotalPoints(userId));
    }

    @PutMapping("/{id}")
    public ResponseEntity<Void> updateReason(@PathVariable Long id, @RequestBody UpdateReasonRequest request) {
        pointsService.updateReason(id, request);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/{userId}")
    public ResponseEntity<Void> deleteUserPoints(@PathVariable String userId) {
        pointsService.deleteUserPoints(userId);
        return ResponseEntity.noContent().build();
    }
}
