package com.example.demo.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import lombok.Data;

@Data
public class AddPointsRequest {
    @NotBlank(message = "userId is required")
    private String userId;

    // Points are reward accruals: amount must be strictly positive (> 0). This
    // keeps per-user totals monotonic, which is what lets the leaderboard use
    // `ZADD GT` to stay correct under out-of-order writes. See HELP.md.
    @NotNull(message = "amount is required")
    @Positive(message = "amount must be positive")
    private Integer amount;

    private String reason;
}
