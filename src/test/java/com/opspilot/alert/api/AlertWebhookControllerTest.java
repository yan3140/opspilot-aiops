package com.opspilot.alert.api;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.opspilot.alert.application.AlertIngestionResult;
import com.opspilot.alert.application.AlertIngestionService;
import com.opspilot.alert.application.AlertRateLimitedException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(AlertWebhookController.class)
class AlertWebhookControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AlertIngestionService alertIngestionService;

    @Test
    void accepts_a_valid_alertmanager_payload_and_returns_the_alert_id() throws Exception {
        given(alertIngestionService.ingest(any())).willReturn(AlertIngestionResult.accepted(42L));

        mockMvc.perform(post("/api/v1/alerts/webhook")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "service": "checkout",
                      "environment": "prod",
                      "rule": "HighLatency",
                      "labels": {"zone": "cn-a"}
                    }
                    """))
            .andExpect(status().isAccepted())
            .andExpect(jsonPath("$.alertId").value(42));
    }

    @Test
    void rejects_a_payload_without_a_service_before_ingestion() throws Exception {
        mockMvc.perform(post("/api/v1/alerts/webhook")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "environment": "prod",
                      "rule": "HighLatency",
                      "labels": {"zone": "cn-a"}
                    }
                    """))
            .andExpect(status().isBadRequest());

        verifyNoInteractions(alertIngestionService);
    }

    @Test
    void returns_too_many_requests_when_ingestion_is_rate_limited() throws Exception {
        given(alertIngestionService.ingest(any())).willThrow(new AlertRateLimitedException());

        mockMvc.perform(post("/api/v1/alerts/webhook")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "service": "checkout",
                      "environment": "prod",
                      "rule": "HighLatency",
                      "labels": {"zone": "cn-a"}
                    }
                    """))
            .andExpect(status().isTooManyRequests());
    }
}
