package com.opspilot.alert.controller;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.opspilot.alert.dto.AlertIngestionResult;
import com.opspilot.alert.exception.AlertIngestionPendingException;
import com.opspilot.alert.exception.AlertRateLimitedException;
import com.opspilot.alert.service.AlertIngestionService;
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
            .andExpect(jsonPath("$.code").value("SUCCESS"))
            .andExpect(jsonPath("$.message").value("告警已接收"))
            .andExpect(jsonPath("$.data.alertId").value(42));
    }

    @Test
    void accepts_a_native_alertmanager_webhook_payload() throws Exception {
        given(alertIngestionService.ingest(any())).willReturn(AlertIngestionResult.accepted(43L));

        mockMvc.perform(post("/api/v1/alerts/webhook")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {
                      "receiver": "opspilot",
                      "status": "firing",
                      "commonLabels": {
                        "alertname": "DemoCheckoutHighLatency",
                        "service": "checkout",
                        "environment": "demo",
                        "severity": "warning"
                      },
                      "alerts": [
                        {
                          "labels": {
                            "alertname": "DemoCheckoutHighLatency",
                            "service": "checkout",
                            "environment": "demo",
                            "zone": "local"
                          }
                        }
                      ]
                    }
                    """))
            .andExpect(status().isAccepted())
            .andExpect(jsonPath("$.code").value("SUCCESS"))
            .andExpect(jsonPath("$.data.alertId").value(43));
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
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
            .andExpect(jsonPath("$.message").value("请求参数不合法"))
            .andExpect(jsonPath("$.data.service").value("服务名不能为空"));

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
            .andExpect(status().isTooManyRequests())
            .andExpect(jsonPath("$.code").value("ALERT_RATE_LIMITED"))
            .andExpect(jsonPath("$.message").value("告警接入速率超过限制"));
    }

    @Test
    void returns_service_unavailable_when_same_fingerprint_is_pending_persistence() throws Exception {
        given(alertIngestionService.ingest(any())).willThrow(new AlertIngestionPendingException());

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
            .andExpect(status().isServiceUnavailable())
            .andExpect(jsonPath("$.code").value("ALERT_INGESTION_PENDING"))
            .andExpect(jsonPath("$.message").value("告警正在处理中，请稍后重试"))
            .andExpect(jsonPath("$.data").doesNotExist());
    }

    @Test
    void returns_a_safe_internal_error_for_an_unexpected_exception() throws Exception {
        given(alertIngestionService.ingest(any())).willThrow(new IllegalStateException("database details"));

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
            .andExpect(status().isInternalServerError())
            .andExpect(jsonPath("$.code").value("INTERNAL_ERROR"))
            .andExpect(jsonPath("$.message").value("系统内部错误"));
    }
}
