package com.example.demo.controller;

import com.example.demo.domain.UserPointRecord;
import com.example.demo.service.PointsService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Web-slice test for the @Positive amount rule. Drives the real Spring MVC
 * validation + GlobalExceptionHandler pipeline (no DB/Redis/MQ) with the service
 * mocked, proving the API rejects non-positive amounts with 400 before the
 * service is ever called.
 */
@WebMvcTest(PointsController.class)
class PointsControllerValidationTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private PointsService pointsService;

    @Test
    void addPoints_negativeAmount_returns400_andServiceNotCalled() throws Exception {
        mockMvc.perform(post("/points")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"user_001\",\"amount\":-5,\"reason\":\"x\"}"))
                .andExpect(status().isBadRequest());

        verify(pointsService, never()).addPoints(any());
    }

    @Test
    void addPoints_zeroAmount_returns400_andServiceNotCalled() throws Exception {
        mockMvc.perform(post("/points")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"user_001\",\"amount\":0,\"reason\":\"x\"}"))
                .andExpect(status().isBadRequest());

        verify(pointsService, never()).addPoints(any());
    }

    @Test
    void addPoints_validAmount_returns201() throws Exception {
        when(pointsService.addPoints(any()))
                .thenReturn(new UserPointRecord("user_001", 100, "signup_bonus"));

        mockMvc.perform(post("/points")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userId\":\"user_001\",\"amount\":100,\"reason\":\"signup_bonus\"}"))
                .andExpect(status().isCreated());
    }
}
