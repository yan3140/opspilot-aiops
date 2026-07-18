package com.opspilot.alert.support;

import java.sql.SQLException;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.stereotype.Component;

/**
 * 仅重试连接中断、死锁等瞬时数据库故障；固定三次尝试防止数据库故障时无限占用请求线程。
 */
@Component
public class TransientDatabaseRetryExecutor {

    private static final Logger LOG = LoggerFactory.getLogger(TransientDatabaseRetryExecutor.class);
    private static final long[] BACKOFF_MILLIS = {100L, 300L};

    private final Sleeper sleeper;

    public TransientDatabaseRetryExecutor() {
        this(Thread::sleep);
    }

    TransientDatabaseRetryExecutor(Sleeper sleeper) {
        this.sleeper = sleeper;
    }

    public <T> T execute(Supplier<T> databaseAction) {
        for (int attempt = 0; ; attempt++) {
            try {
                return databaseAction.get();
            } catch (RuntimeException failure) {
                if (!isTransientDatabaseFailure(failure) || attempt >= BACKOFF_MILLIS.length) {
                    throw failure;
                }
                LOG.warn(
                    "数据库瞬时故障，第 {} 次持久化失败，将在 {}ms 后重试",
                    attempt + 1,
                    BACKOFF_MILLIS[attempt]
                );
                backOff(BACKOFF_MILLIS[attempt]);
            }
        }
    }

    private boolean isTransientDatabaseFailure(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof TransientDataAccessException
                || cause instanceof DataAccessResourceFailureException) {
                return true;
            }
            if (cause instanceof SQLException sqlException && isTransientSqlState(sqlException.getSQLState())) {
                return true;
            }
        }
        return false;
    }

    private boolean isTransientSqlState(String sqlState) {
        // SQLState 08 表示连接异常，40 表示事务回滚（例如死锁或序列化失败）。
        return sqlState != null && (sqlState.startsWith("08") || sqlState.startsWith("40"));
    }

    private void backOff(long delayMillis) {
        try {
            sleeper.sleep(delayMillis);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("数据库重试等待被中断", exception);
        }
    }

    @FunctionalInterface
    interface Sleeper {
        void sleep(long delayMillis) throws InterruptedException;
    }
}
