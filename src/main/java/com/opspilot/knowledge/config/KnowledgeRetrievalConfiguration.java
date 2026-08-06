package com.opspilot.knowledge.config;

import com.opspilot.knowledge.core.port.ExactSignalExtractor;
import com.opspilot.knowledge.core.port.FullContextSource;
import com.opspilot.knowledge.core.port.KeywordRetriever;
import com.opspilot.knowledge.core.port.KnowledgeScopeResolver;
import com.opspilot.knowledge.core.port.TokenCounter;
import com.opspilot.knowledge.core.port.VectorRetriever;
import com.opspilot.knowledge.core.retrieval.AdaptiveRetriever;
import com.opspilot.knowledge.core.retrieval.DefaultAdaptiveRetriever;
import com.opspilot.knowledge.core.retrieval.RrfRankFusion;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 组装纯 Java 公共检索内核；数据库与 Spring AI 细节都留在各个 port Adapter 中。 */
@Configuration
@ConditionalOnProperty(name = "spring.ai.vectorstore.type", havingValue = "pgvector")
@EnableConfigurationProperties(KnowledgeRetrievalProperties.class)
public class KnowledgeRetrievalConfiguration {

    @Bean
    AdaptiveRetriever knowledgeAdaptiveRetriever(
        FullContextSource fullContextSource,
        KeywordRetriever keywordRetriever,
        VectorRetriever vectorRetriever,
        KnowledgeScopeResolver scopeResolver,
        TokenCounter tokenCounter,
        ExactSignalExtractor exactSignalExtractor,
        KnowledgeRetrievalProperties properties
    ) {
        return new DefaultAdaptiveRetriever(
            fullContextSource,
            keywordRetriever,
            vectorRetriever,
            scopeResolver,
            tokenCounter,
            exactSignalExtractor,
            new RrfRankFusion.Config(
                properties.keywordWeight(),
                properties.vectorWeight(),
                properties.rrfRankConstant(),
                properties.topK(),
                properties.maxChunksPerDocument()
            )
        );
    }
}
