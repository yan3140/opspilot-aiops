package com.opspilot.diagnosis.controller;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.opspilot.diagnosis.dto.DiagnosisFeedbackRequest;
import com.opspilot.diagnosis.entity.DiagnosisFeedbackEntity;
import com.opspilot.diagnosis.service.DiagnosisFeedbackService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

@WebMvcTest(DiagnosisFeedbackController.class)
class DiagnosisFeedbackControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private DiagnosisFeedbackService feedbackService;

    @Test
    void accepts_helpfulness_feedback_for_a_diagnosis_session() throws Exception {
        mockMvc.perform(post("/api/v1/diagnoses/9/feedback")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"sessionId":"browser-session-1","rating":"HELPFUL","comment":"根因和日志能对上"}
                    """))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.code").value("SUCCESS"))
            .andExpect(jsonPath("$.message").value("诊断反馈已保存"));

        verify(feedbackService).save(eq(9L), org.mockito.ArgumentMatchers.any(DiagnosisFeedbackRequest.class));
    }

    @Test
    void rejects_unknown_rating_and_oversized_comment_before_service_call() throws Exception {
        mockMvc.perform(post("/api/v1/diagnoses/9/feedback")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"sessionId":"browser-session-1","rating":"MAYBE","comment":"bad"}
                    """))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));

        verifyNoInteractions(feedbackService);

        mockMvc.perform(post("/api/v1/diagnoses/9/feedback")
                .contentType(MediaType.APPLICATION_JSON)
                .content("""
                    {"sessionId":"browser-session-1","rating":"NOT_HELPFUL","comment":"%s"}
                    """.formatted("太".repeat(501))))
            .andExpect(status().isBadRequest())
            .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    @Test
    void exposes_feedback_ratings_as_helpful_or_not_helpful_only() {
        org.assertj.core.api.Assertions.assertThat(DiagnosisFeedbackEntity.Rating.values())
            .extracting(Enum::name)
            .containsExactly("HELPFUL", "NOT_HELPFUL");
    }
}
