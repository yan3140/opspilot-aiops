package com.opspilot.workbench.controller;

import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.opspilot.diagnosis.dto.DiagnosisDetailResponse;
import com.opspilot.diagnosis.dto.DiagnosisStatus;
import com.opspilot.diagnosis.service.DiagnosisQueryService;
import com.opspilot.shared.api.ResourceNotFoundException;
import com.opspilot.workbench.dto.DiagnosisListItemResponse;
import com.opspilot.workbench.dto.WorkbenchOverviewResponse;
import com.opspilot.workbench.service.WorkbenchQueryService;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(WorkbenchController.class)
class WorkbenchControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private DiagnosisQueryService diagnosisQueryService;

    @MockitoBean
    private WorkbenchQueryService workbenchQueryService;

    @Test
    void homeShowsDesktopIncidentCommandCenterWithRealDiagnosisQueue() throws Exception {
        given(workbenchQueryService.overview(org.mockito.ArgumentMatchers.any())).willReturn(overview());

        mockMvc.perform(get("/"))
            .andExpect(status().isOk())
            .andExpect(content().string(org.hamcrest.Matchers.containsString("OpsPilot")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("Incident Command Center")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("id=\"stat-strip\"")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("id=\"diagnosis-list\"")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("id=\"diagnosis-preview\"")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("checkout")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("CheckoutHighLatency")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("SUCCEEDED")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("checkout 延迟升高")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("07-24 13:03")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("/diagnoses/42")));
    }

    @Test
    void diagnosisPageShowsAllDiagnosisSections() throws Exception {
        given(diagnosisQueryService.detail(42L)).willReturn(detail());

        mockMvc.perform(get("/diagnoses/42"))
            .andExpect(status().isOk())
            .andExpect(content().string(org.hamcrest.Matchers.containsString("data-diagnosis-id=\"42\"")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("SUCCEEDED")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("id=\"progress-timeline\"")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("id=\"evidence-section\"")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("id=\"citations-section\"")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("id=\"root-causes-section\"")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("id=\"actions-section\"")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("id=\"alert-context\"")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("fingerprint-checkout-001")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("3 occurrences")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("AI Analysis")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("0.86")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("2026-07-24 13:00:00")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("checkout")));
    }

    @Test
    void unknownDiagnosisShows404Page() throws Exception {
        given(diagnosisQueryService.detail(404L)).willThrow(new ResourceNotFoundException("诊断任务不存在: 404"));

        mockMvc.perform(get("/diagnoses/404"))
            .andExpect(status().isNotFound())
            .andExpect(content().string(org.hamcrest.Matchers.containsString("诊断任务不存在: 404")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("返回工作台")));
    }

    @Test
    void diagnosisScriptSupportsRealtimeAnimationCitationHighlightAndFeedbackComment() throws Exception {
        mockMvc.perform(get("/diagnosis.js"))
            .andExpect(status().isOk())
            .andExpect(content().string(org.hamcrest.Matchers.containsString("EventSource")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("is-new")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("highlight-evidence")))
            .andExpect(content().string(org.hamcrest.Matchers.containsString("feedback-comment")));
    }

    private DiagnosisDetailResponse detail() {
        return new DiagnosisDetailResponse(
            42L,
            DiagnosisStatus.SUCCEEDED,
            null,
            new DiagnosisDetailResponse.AlertView(
                7L,
                "checkout",
                "prod",
                "CheckoutHighLatency",
                "fingerprint-checkout-001",
                3L,
                Instant.parse("2026-07-24T04:58:00Z"),
                Instant.parse("2026-07-24T05:00:00Z"),
                Map.of("severity", "critical")
            ),
            new DiagnosisDetailResponse.ResultView(
                "checkout 延迟升高，疑似下游支付接口变慢。",
                0.86,
                List.of(Map.of("title", "支付接口响应慢", "score", 0.86)),
                List.of("E-1"),
                List.of(Map.of("title", "检查 payment p95", "priority", "P1")),
                List.of(Map.of("evidenceId", "E-1", "source", "runbook-checkout.md"))
            ),
            List.of(new DiagnosisDetailResponse.EvidenceView(
                1L,
                "metric",
                "prometheus:checkout_latency_p95",
                "p95 latency > 900ms",
                Instant.parse("2026-07-24T05:00:00Z")
            )),
            List.of(new DiagnosisDetailResponse.ProgressView(
                1L,
                "SUCCEEDED",
                Map.of("message", "诊断完成"),
                Instant.parse("2026-07-24T05:00:30Z")
            ))
        );
    }

    private WorkbenchOverviewResponse overview() {
        var item = new DiagnosisListItemResponse(
            42L,
            7L,
            "checkout",
            "prod",
            "CheckoutHighLatency",
            "critical",
            DiagnosisStatus.SUCCEEDED,
            3L,
            Instant.parse("2026-07-24T05:00:00Z"),
            Instant.parse("2026-07-24T05:03:00Z"),
            "checkout 延迟升高，疑似 payment 下游慢。",
            0.86,
            "诊断完成"
        );
        return new WorkbenchOverviewResponse(
            12L,
            3L,
            8L,
            1L,
            0L,
            List.of(item),
            item
        );
    }
}
