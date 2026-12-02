package io.github.mohamedsalah13.backupmanager.core.util;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.io.OutputStream;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Timeout(60)
class ProcessRunnerTest {

    private static final boolean WINDOWS =
            System.getProperty("os.name", "").toLowerCase().contains("win");

    @Test
    void aCancelledCommandIsKilledEvenWhileItWritesNothing() throws Exception {
        // A wrapper whose child sleeps silently, holding the output pipe open: what a dump tool
        // waiting on a locked table looks like from here.
        List<String> command = WINDOWS
                ? List.of("cmd", "/c", "powershell -NoProfile -Command Start-Sleep -Seconds 30")
                : List.of("sh", "-c", "sleep 30; echo done");
        AtomicBoolean cancelled = new AtomicBoolean();
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        try {
            timer.schedule(() -> cancelled.set(true), 1500, TimeUnit.MILLISECONDS);
            long started = System.nanoTime();

            assertThatThrownBy(() -> ProcessRunner.of(command)
                    .cancelWhen(cancelled::get)
                    .pipeTo(OutputStream.nullOutputStream()))
                    .isInstanceOf(IOException.class)
                    .hasMessageStartingWith("Cancelled");

            assertThat(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - started)).isLessThan(10);
        } finally {
            timer.shutdownNow();
        }
    }
}
