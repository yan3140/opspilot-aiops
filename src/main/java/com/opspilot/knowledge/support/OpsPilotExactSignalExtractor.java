package com.opspilot.knowledge.support;

import com.opspilot.knowledge.core.port.ExactSignalExtractor;
import com.opspilot.knowledge.core.retrieval.ExactMatchType;
import com.opspilot.knowledge.core.retrieval.ExactSignal;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/** 从运维查询中提取适合优先走关键词检索的稳定标识符，而不是把自然语言误判为精确查询。 */
@Component
public class OpsPilotExactSignalExtractor implements ExactSignalExtractor {

    private static final Pattern ERROR_CODE = Pattern.compile("\\b[A-Z][A-Z0-9]*(?:_[A-Z0-9]+)+\\b");
    private static final Pattern CONFIG_KEY = Pattern.compile("\\b[a-zA-Z][a-zA-Z0-9_-]*(?:\\.[a-zA-Z][a-zA-Z0-9_-]*)+\\b");
    private static final Pattern HOST_OR_PORT = Pattern.compile("\\b(?:\\d{1,3}\\.){3}\\d{1,3}(?::\\d{1,5})?\\b|\\b[a-zA-Z0-9.-]+:\\d{2,5}\\b");

    @Override
    public List<ExactSignal> extract(String query) {
        if (query == null || query.isBlank()) {
            return List.of();
        }
        LinkedHashSet<ExactSignal> signals = new LinkedHashSet<>();
        addMatches(signals, ERROR_CODE, ExactMatchType.ERROR_CODE, query);
        addMatches(signals, CONFIG_KEY, ExactMatchType.CONFIG_KEY, query);
        addMatches(signals, HOST_OR_PORT, ExactMatchType.HOST_OR_PORT, query);
        return List.copyOf(signals);
    }

    private void addMatches(
        LinkedHashSet<ExactSignal> signals,
        Pattern pattern,
        ExactMatchType type,
        String query
    ) {
        Matcher matcher = pattern.matcher(query);
        while (matcher.find()) {
            signals.add(new ExactSignal(type, matcher.group()));
        }
    }
}
