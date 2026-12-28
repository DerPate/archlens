package dev.dominikbreu.archlens.extractor.kotlin;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.dominikbreu.archlens.extractor.frontend.FrontendModule;
import dev.dominikbreu.archlens.extractor.frontend.FrontendSettings;
import dev.dominikbreu.archlens.extractor.frontend.ModuleFacts;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Process handling, against real child processes that contain no compiler. */
@Timeout(60)
class KotlinWorkerTest {

    private final KotlinWorker worker = worker(Duration.ofSeconds(20));

    @AfterEach
    void stop() {
        worker.close();
    }

    @Test
    void oneProcessServesAllJobsAndNoneStartsEarly() throws Exception {
        assertThat(worker.pid()).isZero();

        assertThat(analyze("a")).extracting(ModuleFacts::module).containsExactly("a");
        long pid = worker.pid();
        assertThat(analyze("b")).extracting(ModuleFacts::module).containsExactly("b");

        assertThat(worker.pid()).isEqualTo(pid).isPositive();
    }

    @ParameterizedTest
    @ValueSource(strings = {"crash", "stale", "garbage", "undecodable"})
    void brokenRepliesAreDiscardedAndTheNextJobGetsAFreshProcess(String behavior) throws Exception {
        analyze("a");
        ProcessHandle broken = ProcessHandle.of(worker.pid()).orElseThrow();

        assertThatThrownBy(() -> analyze(behavior)).isInstanceOf(IOException.class);

        assertThat(broken.isAlive()).isFalse();
        assertThat(analyze("b")).extracting(ModuleFacts::module).containsExactly("b");
        assertThat(worker.pid()).isNotEqualTo(broken.pid());
    }

    @Test
    void aFailedJobKeepsTheHealthyProcess() throws Exception {
        analyze("a");
        long pid = worker.pid();

        assertThatThrownBy(() -> analyze("failing"))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("out of ideas");

        assertThat(analyze("b")).hasSize(1);
        assertThat(worker.pid()).isEqualTo(pid);
    }

    @Test
    void aJobPastItsDeadlineEndsTheProcess() throws Exception {
        try (KotlinWorker impatient = worker(Duration.ofSeconds(2))) {
            assertThatThrownBy(() -> impatient.analyze(List.of(module("hang"))))
                    .isInstanceOf(IOException.class)
                    .hasMessageContaining("2 seconds");
            assertThat(impatient.pid()).isZero();
            assertThat(impatient.analyze(List.of(module("a")))).hasSize(1);
        }
    }

    @Test
    void cancellationKeepsAWorkerThatCleansUp() throws Exception {
        analyze("a");
        long pid = worker.pid();

        cancelWhileRunning("slow");

        assertThat(worker.pid()).isEqualTo(pid);
        assertThat(analyze("b")).extracting(ModuleFacts::module).containsExactly("b");
    }

    @Test
    void cancellationEndsAWorkerThatDoesNotReact() throws Exception {
        analyze("a");
        ProcessHandle stuck = ProcessHandle.of(worker.pid()).orElseThrow();

        cancelWhileRunning("hang");

        assertThat(stuck.isAlive()).isFalse();
        assertThat(analyze("b")).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"outdated", "silent"})
    void aWorkerThatDoesNotIntroduceItselfIsNotUsed(String startup) {
        try (KotlinWorker wrong = new KotlinWorker(
                () -> command(startup),
                new KotlinWorker.Limits(
                        Duration.ofSeconds(2), Duration.ofSeconds(20), Duration.ofSeconds(1), Duration.ofMinutes(5)))) {
            assertThatThrownBy(() -> wrong.analyze(List.of(module("a")))).isInstanceOf(IOException.class);
            assertThat(wrong.pid()).isZero();
        }
    }

    @Test
    void anIdleProcessEndsAndTheNextJobStartsAnother() throws Exception {
        try (KotlinWorker shortLived = new KotlinWorker(
                () -> command(""),
                new KotlinWorker.Limits(
                        Duration.ofSeconds(20),
                        Duration.ofSeconds(20),
                        Duration.ofSeconds(1),
                        Duration.ofMillis(300)))) {
            shortLived.analyze(List.of(module("a")));
            ProcessHandle first = ProcessHandle.of(shortLived.pid()).orElseThrow();

            first.onExit().get(10, TimeUnit.SECONDS);

            assertThat(shortLived.pid()).isZero();
            assertThat(shortLived.analyze(List.of(module("b")))).hasSize(1);
        }
    }

    @Test
    void closingEndsTheProcessEvenDuringAJob() throws Exception {
        analyze("a");
        ProcessHandle process = ProcessHandle.of(worker.pid()).orElseThrow();
        FutureTask<List<ModuleFacts>> running = new FutureTask<>(() -> analyze("hang"));
        Thread.ofPlatform().start(running);
        Thread.sleep(300);

        worker.close();

        assertThat(process.onExit().get(5, TimeUnit.SECONDS).isAlive()).isFalse();
        assertThatThrownBy(() -> running.get(5, TimeUnit.SECONDS)).hasCauseInstanceOf(IOException.class);
        assertThatThrownBy(() -> analyze("a")).isInstanceOf(IOException.class).hasMessageContaining("closed");
    }

    private void cancelWhileRunning(String behavior) throws Exception {
        FutureTask<List<ModuleFacts>> job = new FutureTask<>(() -> analyze(behavior));
        Thread thread = Thread.ofPlatform().start(job);
        Thread.sleep(300);
        thread.interrupt();
        assertThatThrownBy(() -> job.get(10, TimeUnit.SECONDS)).hasCauseInstanceOf(InterruptedException.class);
    }

    private List<ModuleFacts> analyze(String behavior) throws IOException, InterruptedException {
        return worker.analyze(List.of(module(behavior)));
    }

    private static KotlinWorker worker(Duration job) {
        return new KotlinWorker(
                () -> command(""),
                new KotlinWorker.Limits(Duration.ofSeconds(20), job, Duration.ofSeconds(1), Duration.ofMinutes(5)));
    }

    private static List<String> command(String startup) {
        return List.of(
                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-XX:TieredStopAtLevel=1",
                "-cp",
                System.getProperty("java.class.path"),
                FakeWorker.class.getName(),
                startup);
    }

    private static FrontendModule module(String id) {
        return new FrontendModule(id, "/none", List.of(), List.of(), List.of(), FrontendSettings.UNKNOWN);
    }

    @Test
    void aJobThatDoesNotFitIntoAFrameFailsAtOnce() throws Exception {
        analyze("a");
        long pid = worker.pid();
        List<String> texts = new ArrayList<>();
        for (int i = 0; i < 70; i++) texts.add(i + "x".repeat(1024 * 1024));
        FrontendModule huge =
                new FrontendModule("huge", "/none", List.of(), List.of(), texts, FrontendSettings.UNKNOWN);

        assertThatThrownBy(() -> worker.analyze(List.of(huge)))
                .isInstanceOf(IOException.class)
                .hasMessageContaining("too large");

        assertThat(analyze("b")).hasSize(1);
        assertThat(worker.pid()).isEqualTo(pid);
    }
}
