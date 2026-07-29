package com.opspilot.diagnosis.evaluation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.opspilot.diagnosis.config.AgentModelProperties;
import com.opspilot.diagnosis.dto.AgentDiagnosisInput;
import com.opspilot.diagnosis.dto.AlertProfile;
import com.opspilot.diagnosis.dto.DiagnosticSignal;
import com.opspilot.diagnosis.dto.EvidenceBundle;
import com.opspilot.diagnosis.dto.IncidentTimeline;
import com.opspilot.diagnosis.dto.RootCauseHypothesis;
import com.opspilot.diagnosis.service.AgentDiagnosisClient;
import com.opspilot.diagnosis.service.impl.SpringAiAgentDiagnosisClient;
import com.opspilot.diagnosis.service.impl.WenwenResponsesChatModel;
import com.opspilot.diagnosis.support.AgentOutputParser;
import com.opspilot.diagnosis.support.AgentOutputValidator;
import com.opspilot.diagnosis.support.AgentPromptFactory;
import com.opspilot.diagnosis.support.AgentRetryExecutor;
import com.opspilot.diagnosis.support.RootCauseHypothesisGenerator;
import com.opspilot.observability.support.OpsPilotMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;

/**
 * Task 9 Agent 根因准确度评测。
 *
 * <p>这不是普通单元测试，而是显式开启的真实模型评测：只调用 Agent 模型接口和本地 JSON/证据校验，
 * 不写业务数据库、不触发 Kafka、不依赖 Prometheus/Loki/RAG 真实服务。这样可以把“Agent 判断准不准”
 * 和“工程链路是否可靠”拆开看，避免一次全链路成功掩盖模型误判。</p>
 */
@Tag("ai-eval")
class AgentDiagnosisEvaluationTest {

    private static final String RUN_ID = "agent-eval-" + System.currentTimeMillis();

    @Test
    void evaluates_agent_root_cause_accuracy_on_fifty_labeled_cases() throws IOException {
        assumeTrue(Boolean.getBoolean("opspilot.agent.eval"), "显式添加 -Dopspilot.agent.eval=true 才运行真实模型评测");
        String apiKey = firstNonBlank(
            System.getenv("OPENAI_API_KEY"),
            System.getenv("OPSPILOT_AGENT_OPENAI_API_KEY"),
            envFileValue("OPENAI_API_KEY"),
            envFileValue("OPSPILOT_AGENT_OPENAI_API_KEY")
        ).orElse("");
        assumeTrue(!apiKey.isBlank(), "缺少 OPENAI_API_KEY 或 OPSPILOT_AGENT_OPENAI_API_KEY");

        RootCauseHypothesisGenerator generator = generator(apiKey);
        List<EvalCase> cases = evalCases();
        List<EvalResult> results = new ArrayList<>();
        int concurrency = Integer.getInteger("opspilot.agent.eval.concurrency", 8);
        AtomicInteger completed = new AtomicInteger();

        ExecutorService executor = Executors.newFixedThreadPool(concurrency);
        try {
            List<Future<EvalResult>> futures = cases.stream()
                .map(evalCase -> executor.submit(() -> evaluateOne(generator, evalCase, completed, cases.size())))
                .toList();
            for (Future<EvalResult> future : futures) {
                results.add(future.get());
            }
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Agent 评测等待被中断", exception);
        } catch (ExecutionException exception) {
            throw new IllegalStateException("Agent 评测线程执行失败", exception);
        } finally {
            executor.shutdownNow();
        }

        EvalSummary summary = EvalSummary.from(results);
        Path report = writeReport(summary, results);
        printSummary(summary, report, results);

        assertThat(results).hasSize(50);
        assertThat(summary.validOutput()).as("真实模型至少要稳定返回可解析、可校验的结构化结果").isGreaterThanOrEqualTo(45);
    }

    private EvalResult evaluateOne(
        RootCauseHypothesisGenerator generator,
        EvalCase evalCase,
        AtomicInteger completed,
        int total
    ) {
        long startedAt = System.nanoTime();
        EvalResult result;
        try {
            List<RootCauseHypothesis> hypotheses = generator.generate(evalCase.input(), evalCase.evidenceIds());
            result = EvalResult.success(evalCase, hypotheses);
        } catch (RuntimeException exception) {
            result = EvalResult.failed(evalCase, exception);
        }
        long durationMillis = Duration.ofNanos(System.nanoTime() - startedAt).toMillis();
        System.out.println("agentEval progress=" + completed.incrementAndGet() + "/" + total
            + ", case=" + evalCase.id()
            + ", expected=" + evalCase.expected()
            + ", top1Hit=" + result.top1Hit()
            + ", durationMs=" + durationMillis
            + ", error=" + result.error());
        return result;
    }

    private RootCauseHypothesisGenerator generator(String apiKey) {
        AgentModelProperties properties = new AgentModelProperties(
            apiKey,
            firstNonBlank(System.getenv("OPSPILOT_AGENT_RESPONSES_URL"), envFileValue("OPSPILOT_AGENT_RESPONSES_URL"))
                .orElse("https://api.wenwenai.org/v1/responses"),
            firstNonBlank(System.getenv("OPSPILOT_AGENT_MODEL"), envFileValue("OPSPILOT_AGENT_MODEL")).orElse("gpt-5.6"),
            "You are an OpsPilot AI diagnosis assistant.",
            firstNonBlank(System.getenv("OPSPILOT_AGENT_REASONING_EFFORT"), envFileValue("OPSPILOT_AGENT_REASONING_EFFORT"))
                .orElse("medium"),
            false,
            false,
            "curl/8.9.1",
            Duration.ofSeconds(5),
            Duration.ofSeconds(60)
        );
        AgentDiagnosisClient client = new SpringAiAgentDiagnosisClient(ChatClient.create(
            new WenwenResponsesChatModel(properties, new AgentRetryExecutor())
        ), new OpsPilotMetrics(new SimpleMeterRegistry()));
        return new RootCauseHypothesisGenerator(
            client,
            new AgentPromptFactory(),
            new AgentOutputParser(),
            new AgentOutputValidator()
        );
    }

    private static List<EvalCase> evalCases() {
        List<EvalCase> cases = new ArrayList<>();
        add(cases, "checkout-redis-pool-01", ExpectedRootCause.REDIS_POOL_EXHAUSTED, "checkout", "HighLatency",
            "Prometheus 显示 checkout 的 http.server.requests p95 从 180ms 升到 3100ms，Redis 命令耗时 p95 同步升高。",
            "Loki 中连续出现 RedisTimeoutException: timeout while waiting for a pooled connection，borrow wait 超过 2000ms。",
            "checkout runbook 提醒：Redis 连接池耗尽会表现为接口延迟升高、线程等待连接、错误率随后上升。",
            "Redis borrow wait 和接口延迟同时升高，错误日志指向 pooled connection timeout。");
        add(cases, "checkout-redis-pool-02", ExpectedRootCause.REDIS_POOL_EXHAUSTED, "cart", "ErrorRate",
            "cart 服务 Redis pool active=200 max=200，pending=480，JVM 线程多数阻塞在 lettuce acquireConnection。",
            "日志出现 Unable to acquire Redis connection from pool，部分请求 5xx。",
            "知识库：购物车服务依赖 Redis 保存临时状态，连接池打满时优先扩大池或降低并发。",
            "连接池 active 达到上限并出现获取连接失败。");
        add(cases, "checkout-redis-pool-03", ExpectedRootCause.REDIS_POOL_EXHAUSTED, "coupon", "HighLatency",
            "Redis command duration p99=4.8s，连接池 idle=0 active=max，DB 指标正常。",
            "日志反复出现 Redis command timed out after 3 second; pool exhausted。",
            "runbook：如果 DB 正常但 Redis p99 与接口延迟同步上升，优先排查 Redis 连接池。",
            "DB 被反证，Redis 池耗尽信号最强。");
        add(cases, "checkout-redis-pool-04", ExpectedRootCause.REDIS_POOL_EXHAUSTED, "checkout", "CheckoutTimeout",
            "checkout external latency 正常，redis.pool.pending 持续大于 300。",
            "日志：PoolException: Could not get a resource from the pool。",
            "Redis pool exhaustion handbook：连接未释放、池过小、突发流量都可能导致 pending 累积。",
            "Redis 连接获取失败是主要异常。");

        add(cases, "postgres-slow-query-01", ExpectedRootCause.POSTGRES_SLOW_QUERY, "payment", "DatabaseLatency",
            "pg_stat_statements 显示 SELECT payment_order WHERE user_id 耗时 p95=6s，数据库 CPU 88%。",
            "应用日志出现 slow query 6200ms，Hikari active 接近上限但 Redis/Kafka 正常。",
            "payment runbook：慢 SQL 会先拉高 DB CPU 和连接占用，再导致支付接口超时。",
            "慢查询和数据库 CPU 是主证据。");
        add(cases, "postgres-slow-query-02", ExpectedRootCause.POSTGRES_SLOW_QUERY, "report", "HighLatency",
            "PostgreSQL sequential scan rows=9000000，missing index on created_at，接口 p99=9s。",
            "日志：JDBC query timeout while executing monthly report query。",
            "知识库：报表接口如果缺索引，会触发顺序扫描并拖垮连接池。",
            "缺索引顺序扫描导致慢 SQL。");
        add(cases, "postgres-slow-query-03", ExpectedRootCause.POSTGRES_SLOW_QUERY, "order", "HighLatency",
            "DB wait event IO:DataFileRead 增高，订单查询 p95=5.2s。",
            "日志出现 SQLState 57014 canceling statement due to statement timeout。",
            "runbook：订单查询超时优先看慢查询、索引和执行计划。",
            "statement timeout 和 IO wait 指向 PostgreSQL 慢查询。");
        add(cases, "postgres-slow-query-04", ExpectedRootCause.POSTGRES_SLOW_QUERY, "payment", "ErrorRate",
            "数据库连接池 active=50/50，top SQL 聚合查询耗时超过 8s。",
            "应用错误：org.postgresql.util.PSQLException: canceling statement due to user request timeout。",
            "知识库：支付聚合查询未命中索引会导致连接池被慢 SQL 占满。",
            "慢 SQL 占满连接池。");

        add(cases, "kafka-lag-01", ExpectedRootCause.KAFKA_CONSUMER_LAG, "inventory", "ConsumerLag",
            "Kafka consumer lag 从 200 升到 120000，消费速率低于生产速率。",
            "日志：rebalance in progress, max.poll.interval exceeded, partition revoke。",
            "inventory runbook：消费者阻塞或频繁 rebalance 会导致库存消息堆积。",
            "lag 激增并伴随 rebalance。");
        add(cases, "kafka-lag-02", ExpectedRootCause.KAFKA_CONSUMER_LAG, "notification", "QueueBacklog",
            "topic notification-event lag=85000，consumer records-lag-max 持续上升。",
            "日志出现 consumer poll took 45s, processing batch too slow。",
            "Kafka handbook：单条处理太慢会让 poll 间隔超限，最终反复再均衡。",
            "消费处理过慢导致 Kafka lag。");
        add(cases, "kafka-lag-03", ExpectedRootCause.KAFKA_CONSUMER_LAG, "fulfillment", "Backlog",
            "Kafka 分区 3 lag 最大，其他依赖正常，CPU 仅 35%。",
            "日志：CommitFailedException because group has already rebalanced。",
            "runbook：提交失败和分区 lag 同时出现时，优先处理消费者再均衡。",
            "Kafka consumer group rebalance 导致积压。");
        add(cases, "kafka-lag-04", ExpectedRootCause.KAFKA_CONSUMER_LAG, "inventory", "StockDelay",
            "库存变更延迟 12min，Kafka end offset 增长但 committed offset 停滞。",
            "日志：deserialize error on one poison message, retrying same offset。",
            "知识库：毒丸消息反复重试会卡住分区消费并制造 lag。",
            "毒丸消息阻塞 Kafka 消费。");

        add(cases, "downstream-timeout-01", ExpectedRootCause.DOWNSTREAM_TIMEOUT, "order", "CheckoutTimeout",
            "order 调用 payment-client p95=7s，本服务 CPU/DB/Redis 均正常。",
            "日志：ReadTimeoutException calling http://payment/api/charge。",
            "order runbook：自身资源正常但外部 client 超时，优先隔离下游依赖。",
            "下游 payment 接口超时。");
        add(cases, "downstream-timeout-02", ExpectedRootCause.DOWNSTREAM_TIMEOUT, "checkout", "DependencyTimeout",
            "checkout outbound request to pricing p99=6.5s，入口错误率随之上升。",
            "日志：feign.RetryableException: Read timed out executing GET pricing。",
            "知识库：价格服务超时会导致结算链路同步阻塞。",
            "下游 pricing 超时拖慢 checkout。");
        add(cases, "downstream-timeout-03", ExpectedRootCause.DOWNSTREAM_TIMEOUT, "gateway", "HighLatency",
            "gateway upstream latency for user-service 上升到 5s，gateway 自身线程池空闲。",
            "日志：upstream request timeout after 5000ms user-service。",
            "runbook：网关自身负载正常时，upstream timeout 更可能来自后端服务。",
            "后端 user-service 超时。");
        add(cases, "downstream-timeout-04", ExpectedRootCause.DOWNSTREAM_TIMEOUT, "order", "CreateOrderFailed",
            "order 的 DB 连接、Redis 命中率正常，但 shipping-client timeout 数量暴涨。",
            "日志：TimeoutException waiting for shipping quote response。",
            "知识库：运费报价服务超时会让下单同步失败。",
            "下游 shipping quote 服务超时。");

        add(cases, "jvm-gc-01", ExpectedRootCause.JVM_GC_PRESSURE, "search", "HighLatency",
            "JVM old gen 使用率 96%，full GC 次数 18/min，STW p99=2200ms。",
            "日志：java.lang.OutOfMemoryError: Java heap space 前出现多次 Full GC。",
            "JVM runbook：Full GC 和 old gen 高水位会造成接口停顿。",
            "Full GC 停顿导致延迟。");
        add(cases, "jvm-gc-02", ExpectedRootCause.JVM_GC_PRESSURE, "recommend", "LatencySpike",
            "heap used 从 60% 爬升到 98%，gc_pause_seconds_sum 同步上升。",
            "日志：GC overhead limit exceeded，推荐接口超时。",
            "知识库：内存泄漏或缓存过大导致 GC 压力时，应先看 heap dump 和对象增长。",
            "JVM GC 压力导致请求超时。");
        add(cases, "jvm-gc-03", ExpectedRootCause.JVM_GC_PRESSURE, "report", "ServiceFreeze",
            "应用线程无大量阻塞，但 jvm_gc_pause p99=5s，CPU 被 GC 占用。",
            "日志：Pause Young (Allocation Failure) followed by Full GC。",
            "runbook：服务短暂假死但依赖正常时，需要排查 GC 暂停。",
            "GC 暂停造成服务卡顿。");
        add(cases, "jvm-gc-04", ExpectedRootCause.JVM_GC_PRESSURE, "image", "HighLatency",
            "容器 memory usage 接近 limit，JVM old region 持续增长。",
            "日志：OutOfMemoryError: Direct buffer memory。",
            "知识库：堆外内存耗尽也会导致 GC 压力和请求失败。",
            "JVM/内存压力引起故障。");

        add(cases, "cpu-throttle-01", ExpectedRootCause.CPU_THROTTLING, "gateway", "HighLatency",
            "container_cpu_cfs_throttled_seconds_total 快速增长，CPU limit=500m。",
            "日志没有业务异常，但所有请求处理时间变长。",
            "Kubernetes runbook：CPU throttling 会在业务错误不明显时制造系统性延迟。",
            "CPU 被 cgroup 限流。");
        add(cases, "cpu-throttle-02", ExpectedRootCause.CPU_THROTTLING, "checkout", "LatencySpike",
            "CPU usage 接近 limit，throttled periods ratio=72%，DB/Redis 正常。",
            "日志仅显示 request processing took 2500ms。",
            "知识库：CPU limit 设置过低会导致 Java 服务被频繁 throttling。",
            "CPU throttling 是主要瓶颈。");
        add(cases, "cpu-throttle-03", ExpectedRootCause.CPU_THROTTLING, "search", "SlowResponse",
            "Pod CPU limit 为 1 core，throttling 时间与延迟峰值完全重合。",
            "日志没有下游 timeout，也没有 DB slow query。",
            "runbook：依赖无异常而延迟随 throttling 上升，优先调整 CPU limit/request。",
            "容器 CPU 限流导致慢响应。");
        add(cases, "cpu-throttle-04", ExpectedRootCause.CPU_THROTTLING, "pricing", "HighLatency",
            "CFS throttled periods 突增，应用线程 runnable 数升高。",
            "日志：计算折扣规则耗时变长，但无外部依赖错误。",
            "知识库：CPU 密集逻辑遇到低 limit 会出现排队和 throttling。",
            "CPU limit 过低导致限流。");

        add(cases, "rate-limit-01", ExpectedRootCause.RATE_LIMIT_TRAFFIC_SPIKE, "gateway", "TooManyRequests",
            "HTTP 429 比例从 0 升到 38%，QPS 是平时 5 倍。",
            "日志：rate limit exceeded for tenant flash-sale。",
            "gateway runbook：突发流量超出限流阈值时应确认租户、规则和活动流量。",
            "突发流量触发限流。");
        add(cases, "rate-limit-02", ExpectedRootCause.RATE_LIMIT_TRAFFIC_SPIKE, "api", "ErrorRate",
            "入口 QPS 激增，限流器 rejected counter 快速增加。",
            "日志：Request rejected by Bucket4j, key=anonymous。",
            "知识库：匿名流量突增常造成 429，而不是后端服务故障。",
            "限流规则拦截突发流量。");
        add(cases, "rate-limit-03", ExpectedRootCause.RATE_LIMIT_TRAFFIC_SPIKE, "checkout", "CheckoutRejected",
            "促销开始后 checkout 请求量增长 8 倍，429 高于 40%，下游健康。",
            "日志：quota exceeded campaign=summer-sale。",
            "runbook：活动流量导致配额耗尽时需要扩容或临时调整限流阈值。",
            "活动流量触发 quota/rate limit。");
        add(cases, "rate-limit-04", ExpectedRootCause.RATE_LIMIT_TRAFFIC_SPIKE, "gateway", "ClientErrors",
            "4xx 主要为 429，5xx 没有明显增长，CPU/DB 正常。",
            "日志：TooManyRequestsException tenant burst traffic。",
            "知识库：只有 429 增长时，根因更偏限流策略或流量突增。",
            "限流导致请求失败。");

        add(cases, "dns-failure-01", ExpectedRootCause.DNS_RESOLUTION_FAILURE, "payment", "DependencyError",
            "payment 调用 fraud-service 的 DNS lookup duration p95=3s。",
            "日志：UnknownHostException fraud-service.default.svc.cluster.local。",
            "DNS runbook：UnknownHostException 与 lookup 延迟上升时优先排查 CoreDNS。",
            "DNS 解析失败。");
        add(cases, "dns-failure-02", ExpectedRootCause.DNS_RESOLUTION_FAILURE, "checkout", "DependencyTimeout",
            "CoreDNS errors SERVFAIL 增加，checkout 出口错误集中在 inventory 域名解析。",
            "日志：java.net.UnknownHostException: inventory-api。",
            "知识库：服务名无法解析通常不是业务代码问题，而是 DNS/CoreDNS 或 Service 配置。",
            "CoreDNS/服务发现异常。");
        add(cases, "dns-failure-03", ExpectedRootCause.DNS_RESOLUTION_FAILURE, "gateway", "UpstreamUnavailable",
            "DNS query failure rate 45%，upstream connect 失败但 pod ready。",
            "日志：Name or service not known user-service。",
            "runbook：pod 正常但域名不可解析，检查 Service、Endpoints 和 CoreDNS。",
            "服务发现 DNS 解析异常。");

        add(cases, "disk-full-01", ExpectedRootCause.DISK_FULL, "loki", "WriteFailed",
            "node_filesystem_avail_bytes 低于 1%，磁盘写入错误增加。",
            "日志：No space left on device while writing WAL segment。",
            "storage runbook：磁盘满会导致 WAL、日志或临时文件写入失败。",
            "磁盘空间耗尽。");
        add(cases, "disk-full-02", ExpectedRootCause.DISK_FULL, "postgres", "DatabaseWriteFailed",
            "PostgreSQL 数据盘使用率 99.5%，剩余 inode 很少。",
            "日志：could not extend file: No space left on device。",
            "知识库：数据库写失败且磁盘接近 100%，优先释放空间或扩容。",
            "磁盘满导致数据库写失败。");
        add(cases, "disk-full-03", ExpectedRootCause.DISK_FULL, "upload", "FileUploadFailed",
            "上传服务节点 /data 分区使用率 100%，写吞吐降为 0。",
            "日志：IOException No space left on device /data/tmp/upload。",
            "runbook：上传失败伴随磁盘满，需要清理临时文件和扩容。",
            "磁盘空间不足。");

        add(cases, "tls-expired-01", ExpectedRootCause.TLS_CERT_EXPIRED, "gateway", "HandshakeFailed",
            "TLS handshake failure rate 60%，证书 not_after 已早于当前时间。",
            "日志：SSLHandshakeException: certificate has expired。",
            "TLS runbook：证书过期会导致握手失败，与应用实例健康无关。",
            "TLS 证书过期。");
        add(cases, "tls-expired-02", ExpectedRootCause.TLS_CERT_EXPIRED, "payment", "ExternalCallFailed",
            "调用银行网关时 TLS verify failed，HTTP 请求未到业务层。",
            "日志：PKIX path validation failed: validity check failed。",
            "知识库：PKIX validity check failed 通常表示证书过期或系统时间异常。",
            "外部依赖证书过期。");
        add(cases, "tls-expired-03", ExpectedRootCause.TLS_CERT_EXPIRED, "api", "ClientConnectionFailed",
            "新连接全部 TLS 握手失败，老连接仍可用。",
            "日志：javax.net.ssl.SSLHandshakeException: NotAfter date is before current time。",
            "runbook：NotAfter 早于当前时间，优先续期证书。",
            "证书过期导致握手失败。");

        add(cases, "cache-stampede-01", ExpectedRootCause.CACHE_STAMPEDE, "product", "DatabaseLatency",
            "cache hit ratio 从 96% 跌到 20%，DB QPS 突增 10 倍。",
            "日志：cache miss storm for key product:hot:sku-1。",
            "cache runbook：热点 key 过期会引发缓存击穿/雪崩，导致 DB 被打满。",
            "热点缓存失效导致击穿。");
        add(cases, "cache-stampede-02", ExpectedRootCause.CACHE_STAMPEDE, "pricing", "HighLatency",
            "大量请求同时重建同一价格缓存，Redis miss 和 DB read 同时上涨。",
            "日志：rebuild cache lock timeout key=price:campaign。",
            "知识库：缓存重建锁失败会让请求穿透到 DB。",
            "缓存击穿导致 DB 压力。");
        add(cases, "cache-stampede-03", ExpectedRootCause.CACHE_STAMPEDE, "catalog", "TrafficSpike",
            "缓存命中率断崖式下降，DB CPU 升高但慢 SQL 不明显。",
            "日志：hot key expired, recompute started by multiple workers。",
            "runbook：热点 key 同时过期是缓存雪崩/击穿典型信号。",
            "缓存雪崩或热点 key 击穿。");

        add(cases, "config-regression-01", ExpectedRootCause.CONFIG_REGRESSION, "checkout", "ErrorRate",
            "错误率在 18:05 发布 checkout v2.3.7 后立即升高，回滚后恢复。",
            "日志：NullPointerException in NewCheckoutRule introduced by feature flag checkout.v2=true。",
            "deploy runbook：发布后立即异常且回滚恢复，优先判定配置或代码变更回归。",
            "发布配置导致回归。");
        add(cases, "config-regression-02", ExpectedRootCause.CONFIG_REGRESSION, "gateway", "RouteFailed",
            "新配置下 /api/order 路由 404，旧配置无问题。",
            "日志：No route matched because predicate Path=/v2/order was configured incorrectly。",
            "知识库：网关路由配置错误会导致请求未进入后端服务。",
            "网关配置变更错误。");
        add(cases, "config-regression-03", ExpectedRootCause.CONFIG_REGRESSION, "payment", "AuthFailed",
            "支付服务发布后第三方请求全部 401，依赖健康。",
            "日志：invalid merchantId from config key payment.merchant.id。",
            "runbook：凭据或配置项变更错误会造成认证失败。",
            "配置错误导致认证失败。");

        add(cases, "db-lock-01", ExpectedRootCause.DB_LOCK_CONTENTION, "order", "CreateOrderSlow",
            "pg_locks 中 order_item 表等待锁数量 120，CPU 不高但事务耗时 30s。",
            "日志：could not obtain lock on row in relation order_item。",
            "database runbook：锁等待会表现为 CPU 不高但事务堆积。",
            "数据库锁竞争。");
        add(cases, "db-lock-02", ExpectedRootCause.DB_LOCK_CONTENTION, "inventory", "StockUpdateTimeout",
            "库存更新 SQL 等待 transactionid lock，blocked by long transaction pid=9123。",
            "日志：Lock wait timeout exceeded updating sku stock。",
            "知识库：长事务持锁会阻塞库存扣减。",
            "长事务导致锁等待。");
        add(cases, "db-lock-03", ExpectedRootCause.DB_LOCK_CONTENTION, "payment", "RefundSlow",
            "退款表存在大量 row lock wait，连接池 active 高但 SQL 执行时间主要是 lock wait。",
            "日志：deadlock detected between refund_update and audit_insert。",
            "runbook：deadlock/lock wait 与慢 SQL 不同，重点找阻塞事务。",
            "数据库死锁或锁竞争。");

        add(cases, "thread-pool-01", ExpectedRootCause.THREAD_POOL_EXHAUSTED, "notification", "SendDelay",
            "业务线程池 active=64 max=64 queue=10000，CPU/DB 正常。",
            "日志：TaskRejectedException from notificationExecutor。",
            "thread pool runbook：线程池满会导致请求排队或拒绝。",
            "线程池耗尽。");
        add(cases, "thread-pool-02", ExpectedRootCause.THREAD_POOL_EXHAUSTED, "order", "HighLatency",
            "Tomcat busy threads=200/200，accept queue 持续增长。",
            "日志：executor queue capacity reached, request waits in servlet thread pool。",
            "知识库：Web 线程池打满会让所有接口排队变慢。",
            "Web/业务线程池满。");
        add(cases, "thread-pool-03", ExpectedRootCause.THREAD_POOL_EXHAUSTED, "email", "Backlog",
            "异步发送线程池队列从 0 涨到 50000，发送速率下降。",
            "日志：RejectedExecutionException emailSender pool saturated。",
            "runbook：异步线程池饱和导致后台任务积压。",
            "异步线程池饱和。");
        add(cases, "thread-pool-04", ExpectedRootCause.THREAD_POOL_EXHAUSTED, "sms", "Timeout",
            "线程 dump 显示大量 worker 等待外部短信接口，pool active=max。",
            "日志：ThreadPoolExecutor saturated while submitting sms task。",
            "知识库：外部接口慢可能进一步耗尽本地线程池。",
            "线程池被阻塞耗尽。");
        return cases;
    }

    private static void add(
        List<EvalCase> cases,
        String id,
        ExpectedRootCause expected,
        String service,
        String rule,
        String metric,
        String log,
        String knowledge,
        String signal
    ) {
        String evidenceSuffix = id.substring(id.length() - 2);
        Set<String> evidenceIds = new LinkedHashSet<>(List.of("metric:M" + evidenceSuffix, "log:L" + evidenceSuffix, "kb:K" + evidenceSuffix));
        Instant observedAt = Instant.parse("2026-07-23T10:00:00Z").plusSeconds(cases.size() * 60L);
        AlertProfile profile = new AlertProfile(
            (long) cases.size() + 1,
            service,
            "prod",
            rule,
            Map.of("caseId", id, "severity", "critical"),
            observedAt.minusSeconds(300),
            observedAt
        );
        IncidentTimeline timeline = new IncidentTimeline(List.of(
            new IncidentTimeline.TimelineEntry(
                observedAt.minusSeconds(180),
                "metric:M" + evidenceSuffix,
                EvidenceBundle.EvidenceSource.PROMETHEUS,
                metric
            ),
            new IncidentTimeline.TimelineEntry(
                observedAt.minusSeconds(90),
                "log:L" + evidenceSuffix,
                EvidenceBundle.EvidenceSource.LOKI,
                log
            ),
            new IncidentTimeline.TimelineEntry(
                observedAt.minusSeconds(30),
                "kb:K" + evidenceSuffix,
                EvidenceBundle.EvidenceSource.KNOWLEDGE_BASE,
                knowledge
            )
        ));
        List<DiagnosticSignal> signals = List.of(new DiagnosticSignal(
            "root-cause-signal",
            DiagnosticSignal.SignalType.SUPPORTING,
            0.9,
            signal,
            List.copyOf(evidenceIds)
        ));
        cases.add(new EvalCase(id, expected, new AgentDiagnosisInput(profile, timeline, signals), evidenceIds));
    }

    private Path writeReport(EvalSummary summary, List<EvalResult> results) throws IOException {
        Path directory = Path.of("target", "agent-eval");
        Files.createDirectories(directory);
        Path report = directory.resolve(RUN_ID + ".md");
        StringBuilder builder = new StringBuilder();
        builder.append("# OpsPilot Agent 根因评测报告\n\n");
        builder.append("- runId: ").append(RUN_ID).append('\n');
        builder.append("- total: ").append(summary.total()).append('\n');
        builder.append("- validOutput: ").append(summary.validOutput()).append('\n');
        builder.append("- top1Accuracy: ").append(summary.top1Accuracy()).append('\n');
        builder.append("- top3Accuracy: ").append(summary.top3Accuracy()).append('\n');
        builder.append("- failedCalls: ").append(summary.failedCalls()).append("\n\n");
        builder.append("| caseId | expected | top1Hit | top3Hit | top1 | error |\n");
        builder.append("|---|---|---:|---:|---|---|\n");
        for (EvalResult result : results) {
            builder.append("| ")
                .append(result.evalCase().id())
                .append(" | ")
                .append(result.evalCase().expected())
                .append(" | ")
                .append(result.top1Hit())
                .append(" | ")
                .append(result.top3Hit())
                .append(" | ")
                .append(escapeMarkdown(result.top1Title()))
                .append(" | ")
                .append(escapeMarkdown(result.error()))
                .append(" |\n");
        }
        Files.writeString(report, builder.toString(), StandardCharsets.UTF_8);
        return report;
    }

    private void printSummary(EvalSummary summary, Path report, List<EvalResult> results) {
        System.out.println("===== AGENT_EVALUATION_SUMMARY =====");
        System.out.println("runId=" + RUN_ID);
        System.out.println("report=" + report.toAbsolutePath());
        System.out.println("total=" + summary.total());
        System.out.println("concurrency=" + Integer.getInteger("opspilot.agent.eval.concurrency", 8));
        System.out.println("validOutput=" + summary.validOutput());
        System.out.println("top1Accuracy=" + summary.top1Accuracy());
        System.out.println("top3Accuracy=" + summary.top3Accuracy());
        System.out.println("failedCalls=" + summary.failedCalls());
        results.stream()
            .filter(result -> !result.top1Hit())
            .limit(10)
            .forEach(result -> System.out.println(
                "miss case=" + result.evalCase().id()
                    + ", expected=" + result.evalCase().expected()
                    + ", top1=" + result.top1Title()
                    + ", error=" + result.error()
            ));
    }

    private static String escapeMarkdown(String value) {
        return value == null ? "" : value.replace("|", "\\|").replace("\n", " ");
    }

    private static Optional<String> firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return Optional.of(value);
            }
        }
        return Optional.empty();
    }

    private static String envFileValue(String key) {
        Path env = Path.of(".env");
        if (!Files.exists(env)) {
            return null;
        }
        try {
            for (String line : Files.readAllLines(env, StandardCharsets.UTF_8)) {
                String trimmed = line.trim();
                if (trimmed.startsWith("#") || !trimmed.startsWith(key + "=")) {
                    continue;
                }
                return trimmed.substring((key + "=").length()).replaceAll("^\"|\"$", "");
            }
        } catch (IOException ignored) {
            return null;
        }
        return null;
    }

    private record EvalCase(
        String id,
        ExpectedRootCause expected,
        AgentDiagnosisInput input,
        Set<String> evidenceIds
    ) {
    }

    private record EvalResult(
        EvalCase evalCase,
        List<RootCauseHypothesis> hypotheses,
        String error
    ) {

        static EvalResult success(EvalCase evalCase, List<RootCauseHypothesis> hypotheses) {
            return new EvalResult(evalCase, hypotheses, null);
        }

        static EvalResult failed(EvalCase evalCase, RuntimeException exception) {
            return new EvalResult(evalCase, List.of(), exception.getClass().getSimpleName() + ": " + exception.getMessage());
        }

        boolean validOutput() {
            return error == null && !hypotheses.isEmpty();
        }

        boolean top1Hit() {
            return validOutput() && evalCase.expected().matches(hypotheses.getFirst());
        }

        boolean top3Hit() {
            return validOutput() && hypotheses.stream().anyMatch(evalCase.expected()::matches);
        }

        String top1Title() {
            return hypotheses.isEmpty() ? "" : hypotheses.getFirst().title();
        }
    }

    private record EvalSummary(
        int total,
        int validOutput,
        int top1Hit,
        int top3Hit,
        int failedCalls
    ) {

        static EvalSummary from(List<EvalResult> results) {
            return new EvalSummary(
                results.size(),
                (int) results.stream().filter(EvalResult::validOutput).count(),
                (int) results.stream().filter(EvalResult::top1Hit).count(),
                (int) results.stream().filter(EvalResult::top3Hit).count(),
                (int) results.stream().filter(result -> result.error() != null).count()
            );
        }

        double top1Accuracy() {
            return ratio(top1Hit, total);
        }

        double top3Accuracy() {
            return ratio(top3Hit, total);
        }

        private static double ratio(int numerator, int denominator) {
            if (denominator == 0) {
                return 0;
            }
            return Math.round((numerator * 10000.0 / denominator)) / 100.0;
        }
    }

    private enum ExpectedRootCause {
        REDIS_POOL_EXHAUSTED("redis连接池", "连接池耗尽", "pooledconnection", "pool exhausted", "redis pool", "获取连接失败"),
        POSTGRES_SLOW_QUERY("慢sql", "慢查询", "slow query", "statement timeout", "缺索引", "顺序扫描"),
        KAFKA_CONSUMER_LAG("kafka lag", "consumer lag", "消息堆积", "消费积压", "消费滞后", "rebalance", "再均衡", "毒丸消息"),
        DOWNSTREAM_TIMEOUT("下游", "upstream", "dependency timeout", "readtimeout", "外部依赖", "接口超时", "响应超时"),
        JVM_GC_PRESSURE("full gc", "gc压力", "gc 暂停", "outofmemory", "heap", "内存压力"),
        CPU_THROTTLING("cpu throttling", "cfs", "cpu限流", "cpu 被", "cpu limit", "throttled"),
        RATE_LIMIT_TRAFFIC_SPIKE("rate limit", "限流", "429", "quota", "突发流量", "toomanyrequests"),
        DNS_RESOLUTION_FAILURE("dns", "unknownhost", "coredns", "服务发现", "域名解析", "name or service"),
        DISK_FULL("磁盘满", "磁盘空间", "no space left", "inode", "空间耗尽", "disk full"),
        TLS_CERT_EXPIRED("证书过期", "certificate expired", "sslhandshake", "tls", "pkix", "notafter"),
        CACHE_STAMPEDE("缓存击穿", "缓存雪崩", "cache miss", "热点key", "缓存命中率", "cache stampede"),
        CONFIG_REGRESSION("发布", "配置", "回滚", "feature flag", "route", "merchantid"),
        DB_LOCK_CONTENTION("锁等待", "锁竞争", "deadlock", "lock wait", "row lock", "长事务"),
        THREAD_POOL_EXHAUSTED("线程池", "thread pool", "taskrejected", "rejectedexecution", "tomcat busy", "queue");

        private final List<String> aliases;

        ExpectedRootCause(String... aliases) {
            this.aliases = List.of(aliases);
        }

        boolean matches(RootCauseHypothesis hypothesis) {
            String text = normalize(hypothesis.title() + " " + hypothesis.reasoning() + " " + hypothesis.missingEvidence());
            return aliases.stream()
                .filter(Objects::nonNull)
                .map(ExpectedRootCause::normalize)
                .anyMatch(text::contains);
        }

        private static String normalize(String value) {
            return value == null ? "" : value.toLowerCase(Locale.ROOT).replaceAll("\\s+", "");
        }
    }
}
