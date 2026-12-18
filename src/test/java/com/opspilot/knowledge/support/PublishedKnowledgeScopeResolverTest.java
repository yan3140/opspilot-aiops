package com.opspilot.knowledge.support;

import com.opspilot.knowledge.repository.KnowledgeDocumentRepository;
import com.opspilot.knowledge.core.retrieval.*;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class PublishedKnowledgeScopeResolverTest {
    @Test
    void businessHintsDoNotExcludeGenericManualsButExplicitScopeDoes() {
        var repository = mock(KnowledgeDocumentRepository.class);
        when(repository.selectPublishedDocumentIds()).thenReturn(Set.of("1", "2"));
        var resolver = new PublishedKnowledgeScopeResolver(repository);
        assertThat(resolver.resolve(query(Map.of())).documentIds()).containsExactlyInAnyOrder("1", "2");
        assertThat(resolver.resolve(query(Map.of("documentIds", "2,3"))).documentIds()).containsExactly("2");
        assertThat(resolver.resolve(query(Map.of("documentIds", "3"))).documentIds()).isEmpty();
        assertThatThrownBy(() -> resolver.resolve(query(Map.of("documentIds", ""))))
            .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> resolver.resolve(query(Map.of("environment", "prod"))))
            .isInstanceOf(IllegalArgumentException.class);
    }

    private RetrievalQuery query(Map<String, String> filters) {
        return new RetrievalQuery("opspilot", "timeout", Map.of("service", "checkout", "environment", "prod"),
            filters, RetrievalMode.AUTO, 5, 10, new ContextBudget(8192, 1024, 512), "trace");
    }
}
