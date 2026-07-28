package com.opspilot.diagnosis.controller;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.opspilot.diagnosis.dto.DiagnosisDetailResponse;
import com.opspilot.diagnosis.dto.DiagnosisStatus;
import com.opspilot.diagnosis.service.DiagnosisQueryService;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(DiagnosisQueryController.class)
class DiagnosisQueryControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private DiagnosisQueryService queryService;

    @Test
    void returns_diagnosis_detail_without_leaking_internal_prompt_or_secret_fields() throws Exception {
        given(queryService.detail(7L)).willReturn(new DiagnosisDetailResponse(
            7L,
            DiagnosisStatus.SUCCEEDED,
            null,
            new DiagnosisDetailResponse.AlertView(
                42L,
                "checkout",
                "prod",
                "HighLatency",
                "fingerprint-api-test",
                2L,
                Instant.parse("2026-07-24T04:58:00Z"),
                Instant.parse("2026-07-24T05:00:00Z"),
                Map.of("severity", "critical")
            ),
            new DiagnosisDetailResponse.ResultView(
                "最可能原因：Redis 连接池耗尽",
                0.88,
                List.of(Map.of("title", "Redis 连接池耗尽")),
                List.of("metric:M1", "log:L1"),
                List.of(Map.of("title", "人工检查 Redis 连接池")),
                List.of()
            ),
            List.of(),
            List.of()
        ));

        mockMvc.perform(get("/api/v1/diagnoses/7"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value("SUCCESS"))
            .andExpect(jsonPath("$.message").value("诊断详情已返回"))
            .andExpect(jsonPath("$.data.diagnosisId").value(7))
            .andExpect(jsonPath("$.data.status").value("SUCCEEDED"))
            .andExpect(jsonPath("$.data.alert.service").value("checkout"))
            .andExpect(jsonPath("$.data.result.summary").value("最可能原因：Redis 连接池耗尽"))
            .andExpect(content().string(not(containsString("prompt"))))
            .andExpect(content().string(not(containsString("apiKey"))));
    }
}
