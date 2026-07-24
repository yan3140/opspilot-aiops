package com.opspilot.progress.controller;

import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.opspilot.progress.entity.ProgressEventEntity;
import com.opspilot.progress.repository.ProgressEventRepository;
import com.opspilot.progress.service.impl.ProgressEventServiceImpl;
import java.util.List;
import java.util.Map;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

@ExtendWith(MockitoExtension.class)
class DiagnosisProgressControllerTest {

    @Mock
    private ProgressEventRepository repository;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        var service = new ProgressEventServiceImpl(repository, false);
        mockMvc = MockMvcBuilders.standaloneSetup(new DiagnosisProgressController(service)).build();
    }

    @Test
    void streams_only_events_after_last_event_id_and_completes_when_terminal_event_is_replayed() throws Exception {
        given(repository.selectByDiagnosisTaskIdAfter(12L, 3L)).willReturn(List.of(
            ProgressEventEntity.of(12L, 4L, "REASONING", Map.of("message", "Agent 正在分析")),
            ProgressEventEntity.of(12L, 5L, "SUCCEEDED", Map.of("message", "诊断完成"))
        ));

        MvcResult result = mockMvc.perform(get("/api/v1/diagnoses/12/events")
                .header("Last-Event-ID", "3")
                .accept(MediaType.TEXT_EVENT_STREAM))
            .andExpect(request().asyncStarted())
            .andReturn();

        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch(result))
            .andExpect(status().isOk())
            .andExpect(mvcResult -> org.assertj.core.api.Assertions
                .assertThat(mvcResult.getResponse().getContentType())
                .contains(MediaType.TEXT_EVENT_STREAM_VALUE))
            .andExpect(mvcResult -> {
                String body = mvcResult.getResponse().getContentAsString(StandardCharsets.UTF_8);
                org.assertj.core.api.Assertions.assertThat(body)
                    .contains("id:4")
                    .contains("event:diagnosis-progress")
                    .contains("Agent 正在分析")
                    .contains("id:5")
                    .contains("诊断完成");
            });
    }
}
