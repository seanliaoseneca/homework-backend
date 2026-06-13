package com.example.demo.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

@Data
public class AddPointsRequest {
    @NotBlank(message = "userId is required")
    private String userId;

    @NotNull(message = "amount is required")
    private Integer amount;

    private String reason;
}
