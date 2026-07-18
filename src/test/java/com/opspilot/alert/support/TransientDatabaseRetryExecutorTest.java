package com.opspilot.alert.support;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.dao.TransientDataAccessResourceException;

class TransientDatabaseRetryExecutorTest {

    @Test
    void retries_transient_database_failures_twice_with_bounded_backoff() {
        List<Long> delays = new ArrayList<>();
        AtomicInteger attempts = new AtomicInteger();
        TransientDatabaseRetryExecutor executor = new TransientDatabaseRetryExecutor(delays::add);

        String result = executor.execute(() -> {
            if (attempts.incrementAndGet() < 3) {
                throw new TransientDataAccessResourceException("database unavailable");
            }
            return "saved";
        });

        assertThat(result).isEqualTo("saved");
        assertThat(attempts).hasValue(3);
        assertThat(delays).containsExactly(100L, 300L);
    }

    @Test
    void stops_after_three_transient_failures() {
        AtomicInteger attempts = new AtomicInteger();
        TransientDatabaseRetryExecutor executor = new TransientDatabaseRetryExecutor(delay -> { });

        assertThatThrownBy(() -> executor.execute(() -> {
            attempts.incrementAndGet();
            throw new TransientDataAccessResourceException("database unavailable");
        })).isInstanceOf(TransientDataAccessResourceException.class);

        assertThat(attempts).hasValue(3);
    }

    @Test
    void does_not_retry_non_transient_failures() {
        AtomicInteger attempts = new AtomicInteger();
        TransientDatabaseRetryExecutor executor = new TransientDatabaseRetryExecutor(delay -> { });

        assertThatThrownBy(() -> executor.execute(() -> {
            attempts.incrementAndGet();
            throw new IllegalArgumentException("invalid alert");
        })).isInstanceOf(IllegalArgumentException.class);

        assertThat(attempts).hasValue(1);
    }
}
