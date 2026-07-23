package com.opspilot.diagnosis.support;

import com.opspilot.diagnosis.exception.AgentClientException;
import java.time.Duration;
import java.util.List;
import java.util.function.Consumer;
import org.springframework.stereotype.Component;

/**
 * Agent 网络重试器。
 *
 * <p>只重试短暂网络/限流/5xx 错误；鉴权、参数、404 和数据库持久化失败不在这里盲目重试，
 * 否则会掩盖配置错误或造成重复写入。</p>
 */
@Component
public class AgentRetryExecutor {

    private final List<Duration> backoff;
    private final Consumer<Duration> sleeper;

    public AgentRetryExecutor() {
        this(List.of(Duration.ofSeconds(1), Duration.ofSeconds(2), Duration.ofSeconds(4)), thisThreadSleeper());
    }

    public AgentRetryExecutor(List<Duration> backoff, Consumer<Duration> sleeper) {
        this.backoff = List.copyOf(backoff);
        this.sleeper = sleeper;
    }

    public <T> T execute(RetryableCall<T> call) {
        int attempt = 0;
        while (true) {
            try {
                return call.call();
            } catch (AgentClientException exception) {
                if (!exception.retryable() || attempt >= backoff.size()) {
                    throw exception;
                }
                sleeper.accept(backoff.get(attempt));
                attempt++;
            }
        }
    }

    private static Consumer<Duration> thisThreadSleeper() {
        return duration -> {
            try {
                Thread.sleep(duration.toMillis());
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new AgentClientException("Agent 重试等待被中断", null, false, exception);
            }
        };
    }

    @FunctionalInterface
    public interface RetryableCall<T> {
        T call();
    }
}
