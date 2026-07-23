package com.opspilot.diagnosis.support;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.opspilot.diagnosis.dto.RecommendedAction;
import com.opspilot.diagnosis.dto.RootCauseHypothesis;
import com.opspilot.diagnosis.exception.AgentOutputException;
import java.util.List;
import org.springframework.stereotype.Component;

/** 只接受纯 JSON；Markdown 包裹、解释性文本和半结构化内容都视为模型输出不合格。 */
@Component
public class AgentOutputParser {

    private final ObjectMapper objectMapper = new ObjectMapper();

    public List<RootCauseHypothesis> parseHypotheses(String json) {
        JsonNode node = root(json).path("hypotheses");
        if (!node.isArray()) {
            throw new AgentOutputException("缺少 hypotheses 数组");
        }
        try {
            return objectMapper.readValue(node.traverse(), new TypeReference<>() {
            });
        } catch (java.io.IOException exception) {
            throw new AgentOutputException("候选根因 JSON 不符合契约", exception);
        }
    }

    public List<RecommendedAction> parseActions(String json) {
        JsonNode node = root(json).path("recommendedActions");
        if (!node.isArray()) {
            throw new AgentOutputException("缺少 recommendedActions 数组");
        }
        try {
            return objectMapper.readValue(node.traverse(), new TypeReference<>() {
            });
        } catch (java.io.IOException exception) {
            throw new AgentOutputException("排查建议 JSON 不符合契约", exception);
        }
    }

    private JsonNode root(String json) {
        if (json == null || !json.stripLeading().startsWith("{")) {
            throw new AgentOutputException("模型输出必须是纯 JSON 对象");
        }
        try {
            return objectMapper.readTree(json);
        } catch (JsonProcessingException exception) {
            throw new AgentOutputException("模型输出不是合法 JSON", exception);
        }
    }
}
