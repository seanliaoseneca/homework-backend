package com.example.demo.messaging;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Data
@AllArgsConstructor
@NoArgsConstructor
public class PointsEventMessage {
    private String userId;
    private Integer amount;
    private String reason;
    private LocalDateTime timestamp;
}
