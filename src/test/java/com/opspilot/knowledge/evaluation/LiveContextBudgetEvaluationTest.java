package com.opspilot.knowledge.evaluation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.opspilot.OpsPilotApplication;
import com.opspilot.knowledge.core.retrieval.*;
import com.opspilot.knowledge.service.KnowledgeRetriever;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.assertj.core.api.Assertions.assertThat;

/** 显式启用的只读真实语料回归；常规测试不联网、不消耗模型额度。 */
@EnabledIfSystemProperty(named = "opspilot.rag.live-evaluation", matches = "true")
@SpringBootTest(classes = {OpsPilotApplication.class, LiveContextBudgetEvaluationTest.ReadOnlyConfiguration.class},
    webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "spring.flyway.enabled=false", "spring.sql.init.mode=never",
        "spring.datasource.hikari.read-only=true",
        "spring.datasource.hikari.connection-init-sql=SET default_transaction_read_only = on",
        "spring.kafka.admin.auto-create=false",
        "spring.kafka.listener.auto-startup=false", "opspilot.knowledge.index-worker.enabled=false"
    })
class LiveContextBudgetEvaluationTest {
    @Autowired KnowledgeRetriever retriever;
    @Autowired JdbcTemplate jdbc;
    @Autowired org.springframework.context.ApplicationContext context;
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void evaluatesExistingCorpusWithoutChangingIt() throws Exception {
        Path baseline = Path.of("docs/evaluation/rag-test-2026-09-20");
        Path output = Path.of(System.getProperty("opspilot.rag.evaluation-output", "target/context-budget-evaluation"));
        Files.createDirectories(output);
        assertThat(context.getBeansOfType(org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor.class)).isEmpty();
        assertThat(jdbc.queryForObject("SHOW transaction_read_only", String.class)).isEqualTo("on");
        int documents = jdbc.queryForObject("SELECT count(*) FROM knowledge_document WHERE current_version_id IS NOT NULL", Integer.class);
        int chunks = jdbc.queryForObject("SELECT count(*) FROM knowledge_chunk", Integer.class);
        assertThat(documents).as("same corpus as baseline").isEqualTo(50);
        assertThat(chunks).as("same chunks as baseline").isEqualTo(1110);
        Map<String, String> expectedIds = new LinkedHashMap<>();
        for (String line : Files.readAllLines(baseline.resolve("results.jsonl"))) {
            var row = json.readTree(line);
            expectedIds.put(row.path("id").asText(), row.path("expected_document_id").asText());
        }
        var measurements = new ArrayList<Map<String, Object>>();
        var cases = new ArrayList<Map<String, Object>>();
        var elapsed = new ArrayList<Long>();
        var modes = new LinkedHashMap<String, Integer>();
        var failures = new LinkedHashMap<String, Integer>();
        var selections = new LinkedHashMap<String, Integer>();
        int failed = 0, noResult = 0, degraded = 0, hit1 = 0, hit3 = 0, hit5 = 0;
        double mrr = 0, ndcg = 0;
        for (String line : Files.readAllLines(baseline.resolve("test-cases.jsonl"))) {
            JsonNode sample = json.readTree(line);
            String id = sample.path("id").asText();
            RetrievalResult representative = null;
            for (int repeat = 0; repeat < 3; repeat++) {
                long start = System.nanoTime();
                var row = new LinkedHashMap<String, Object>();
                row.put("id", id);
                row.put("repeat", repeat);
                try {
                    var result = retriever.retrieve(new RetrievalQuery("opspilot", sample.path("question").asText(),
                        Map.of(), Map.of(), RetrievalMode.AUTO, 5, 10, new ContextBudget(8192, 1024, 512), "context-eval-" + id));
                    if (repeat == 0) representative = result;
                    row.put("result", result);
                } catch (RuntimeException exception) {
                    failed++;
                    row.put("failure", exception.getClass().getSimpleName());
                }
                long millis = (System.nanoTime() - start) / 1_000_000;
                row.put("elapsed_ms", millis);
                elapsed.add(millis);
                measurements.add(row);
            }
            var row = new LinkedHashMap<String, Object>();
            row.put("id", id);
            row.put("expected_document_id", expectedIds.get(id));
            if (representative != null) {
                var result = representative;
                // 文档级 Recall：同一文档多个 chunk 不重复占据名次。
                var ids = result.citations().stream().map(c -> c.documentId()).distinct().toList();
                int index = ids.indexOf(expectedIds.get(id));
                int rank = index < 0 ? 0 : index + 1;
                if (rank == 1) hit1++;
                if (rank > 0 && rank <= 3) hit3++;
                if (rank > 0 && rank <= 5) hit5++;
                if (rank > 0) { mrr += 1.0 / rank; ndcg += Math.log(2) / Math.log(rank + 1); }
                if (ids.isEmpty()) noResult++;
                if (result.degraded()) degraded++;
                modes.merge(result.selectedMode().name(), 1, Integer::sum);
                result.degradationReasons().forEach(r -> failures.merge(r.name(), 1, Integer::sum));
                result.selectionReasons().forEach(r -> selections.merge(r.name(), 1, Integer::sum));
                row.put("returned_document_ids", ids);
                row.put("rank", rank == 0 ? null : rank);
                row.put("selected_mode", result.selectedMode());
                row.put("degraded", result.degraded());
            }
            cases.add(row);
        }
        double count = cases.size();
        var summary = new LinkedHashMap<String, Object>();
        summary.put("total_cases", cases.size());
        summary.put("repeats_per_case", 3);
        summary.put("total_measurements", measurements.size());
        summary.put("corpus_documents", documents);
        summary.put("corpus_chunks", chunks);
        summary.put("recall_at_1", hit1 / count);
        summary.put("recall_at_3", hit3 / count);
        summary.put("recall_at_5", hit5 / count);
        summary.put("mean_reciprocal_rank", mrr / count);
        summary.put("nDCG_at_5", ndcg / count);
        summary.put("no_result_rate", noResult / count);
        summary.put("degraded_rate", degraded / count);
        summary.put("failed_measurements", failed);
        summary.put("selected_modes", modes);
        summary.put("source_failures", failures);
        summary.put("selection_reasons", selections);
        summary.put("p50_wall_ms", percentile(elapsed, 0.50));
        summary.put("p95_wall_ms", percentile(elapsed, 0.95));
        summary.put("p99_wall_ms", percentile(elapsed, 0.99));
        summary.put("method", "First repetition for per-case quality, unique document rank, all repetitions for latency; no warmup");
        Files.writeString(output.resolve("summary.json"), json.writerWithDefaultPrettyPrinter().writeValueAsString(summary));
        writeLines(output.resolve("results.jsonl"), cases);
        writeLines(output.resolve("measurements.jsonl"), measurements);
        assertThat(failed).isZero();
    }

    private long percentile(List<Long> values, double quantile) {
        var sorted = values.stream().sorted().toList();
        return sorted.get((int) Math.ceil(sorted.size() * quantile) - 1);
    }

    private void writeLines(Path path, List<Map<String, Object>> rows) throws Exception {
        var lines = new ArrayList<String>();
        for (var row : rows) lines.add(json.writeValueAsString(row));
        Files.write(path, lines);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class ReadOnlyConfiguration {
        @Bean
        static BeanFactoryPostProcessor disableScheduledJobs() {
            return factory -> {
                var registry = (DefaultListableBeanFactory) factory;
                for (String name : registry.getBeanNamesForType(
                    org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor.class, false, false)) {
                    registry.removeBeanDefinition(name);
                }
            };
        }
    }
}
