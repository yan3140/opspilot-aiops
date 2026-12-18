package com.opspilot.knowledge.core.retrieval;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class RankedContextSelectorTest {
    @Test
    void oversizeDoesNotConsumeDocumentQuotaAndDuplicatesDoNotConsumeBudget() {
        record Item(String id, String doc, String text) { }
        var ranked = List.of(new Item("large", "doc", "long".repeat(100)),
            new Item("first", "doc", "one"), new Item("same-text", "other", "one"),
            new Item("second", "doc", "two"), new Item("other", "generic", "three"));
        var selected = RankedContextSelector.selectWithFacts(ranked, 8, 2, 1,
            Item::id, Item::doc, Item::text, item -> item.text().length());
        assertThat(selected.items()).extracting(Item::id).containsExactly("first", "other");
        assertThat(selected.budgetTrimmed()).isTrue();
    }
}
