package com.sharecamera;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

/** Makes a race deterministic: holds a row lock, lets a request run into it, then changes things. */
abstract class HardeningSupport extends IntegrationTest {

    @Autowired
    TransactionTemplate tx;

    /**
     * Runs {@code lockSql} in a transaction, starts the request, waits until it is blocked on a
     * lock (or has already finished), applies {@code change} and commits.
     */
    <T> T whileLocked(String lockSql, UUID id, Callable<T> request, Runnable change) throws Exception {
        CompletableFuture<T> result = new CompletableFuture<>();
        tx.executeWithoutResult(status -> {
            assertThat(jdbc.sql(lockSql).param("id", id).query().listOfRows()).isNotEmpty();
            new Thread(() -> {
                        try {
                            result.complete(request.call());
                        } catch (Throwable e) {
                            result.completeExceptionally(e);
                        }
                    })
                    .start();
            for (int i = 0; i < 300 && !result.isDone() && !someoneIsWaiting(); i++) {
                sleep(10);
            }
            change.run();
        });
        return result.get(30, TimeUnit.SECONDS);
    }

    private boolean someoneIsWaiting() {
        return jdbc.sql("SELECT count(*) FROM pg_locks WHERE NOT granted").query(Integer.class).single() > 0;
    }

    static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    static UUID uuid(String id) {
        return UUID.fromString(id);
    }
}
