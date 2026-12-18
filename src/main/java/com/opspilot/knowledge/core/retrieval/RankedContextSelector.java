package com.opspilot.knowledge.core.retrieval;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.function.Function;
import java.util.function.ToLongFunction;

/** 按排名装入完整证据。过长项不阻塞后续项，去重与单文档配额只对已选项生效。 */
public final class RankedContextSelector {
    private RankedContextSelector() { }

    public static <T> List<T> select(List<T> ranked, long budget, int topK, int perDocument,
                                     Function<T, String> identity, Function<T, String> document,
                                     Function<T, String> content, ToLongFunction<T> cost) {
        return selectWithFacts(ranked, budget, topK, perDocument, identity, document, content, cost).items();
    }

    public static <T> Selection<T> selectWithFacts(List<T> ranked, long budget, int topK, int perDocument,
                                     Function<T, String> identity, Function<T, String> document,
                                     Function<T, String> content, ToLongFunction<T> cost) {
        var selected = new ArrayList<T>();
        boolean budgetTrimmed = false;
        var ids = new HashSet<String>();
        var texts = new HashSet<String>();
        var counts = new HashMap<String, Integer>();
        long remaining = Math.max(0, budget);
        for (T item : ranked) {
            String text = content.apply(item).strip();
            if (text.isEmpty() || ids.contains(identity.apply(item)) || texts.contains(text)
                || counts.getOrDefault(document.apply(item), 0) >= perDocument) {
                continue;
            }
            long tokens = cost.applyAsLong(item);
            if (tokens > remaining) {
                budgetTrimmed = true;
                continue;
            }
            selected.add(item);
            remaining -= tokens;
            ids.add(identity.apply(item));
            texts.add(text);
            counts.merge(document.apply(item), 1, Integer::sum);
            if (selected.size() >= topK) {
                break;
            }
        }
        return new Selection<>(List.copyOf(selected), budgetTrimmed);
    }

    public record Selection<T>(List<T> items, boolean budgetTrimmed) { }
}
