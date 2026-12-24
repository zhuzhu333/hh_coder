/*
 * Licensed to the Apache Software Foundation (ASF) under one or more
 * contributor license agreements.  See the NOTICE file distributed with
 * this work for additional information regarding copyright ownership.
 * The ASF licenses this file to You under the Apache License, Version 2.0
 * (the "License"); you may not use this file except in compliance with
 * the License.  You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.hh.ai.app.runtime;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

class ProcessRunnerTest {

    private static final boolean WINDOWS =
            System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");

    private final ProcessRunner runner = new ProcessRunner();

    private static List<String> shell(String script) {
        return WINDOWS ? List.of("cmd", "/c", script) : List.of("sh", "-c", script);
    }

    @Test
    void runsCommandAndCapturesMergedOutput() {
        ProcessRunner.ProcessResult result = runner.run(shell("echo hello-hh"), Duration.ofSeconds(15));

        assertThat(result.ok()).isTrue();
        assertThat(result.exitCode()).isZero();
        assertThat(result.timedOut()).isFalse();
        assertThat(result.output().trim()).isEqualTo("hello-hh");
        assertThat(result.durationMs()).isGreaterThanOrEqualTo(0L);
        assertThat(result.toExecResult().ok()).isTrue();
    }

    @Test
    void capturesStderrAlongWithStdout() {
        List<String> command = WINDOWS
                ? List.of("cmd", "/c", "echo out-line & echo err-line 1>&2")
                : List.of("sh", "-c", "echo out-line; echo err-line 1>&2");

        ProcessRunner.ProcessResult result = runner.run(command, Duration.ofSeconds(15));

        assertThat(result.ok()).isTrue();
        assertThat(result.output()).contains("out-line").contains("err-line");
    }

    @Test
    void reportsNonZeroExitCode() {
        ProcessRunner.ProcessResult result = runner.run(shell("exit 3"), Duration.ofSeconds(15));

        assertThat(result.timedOut()).isFalse();
        assertThat(result.exitCode()).isEqualTo(3);
        assertThat(result.ok()).isFalse();
        assertThat(result.toExecResult().ok()).isFalse();
        assertThat(result.toExecResult().exitCode()).isEqualTo(3);
    }

    @Test
    void killsProcessWhenTimeoutExceeded() {
        List<String> command = WINDOWS
                ? List.of("powershell", "-NoProfile", "-NonInteractive", "-Command", "Start-Sleep -Seconds 20")
                : List.of("sh", "-c", "sleep 20");

        long start = System.currentTimeMillis();
        ProcessRunner.ProcessResult result = runner.run(command, Duration.ofMillis(400));
        long elapsed = System.currentTimeMillis() - start;

        assertThat(result.timedOut()).isTrue();
        assertThat(result.ok()).isFalse();
        assertThat(result.exitCode()).isEqualTo(-1);
        assertThat(result.durationMs()).isBetween(300L, 15_000L);
        assertThat(elapsed).isLessThan(15_000L);
        ExecResult exec = result.toExecResult();
        assertThat(exec.timedOut()).isTrue();
        assertThat(exec.ok()).isFalse();
        assertThat(exec.exitCode()).isEqualTo(-1);
    }

    @Test
    void truncatesLargeOutputButKeepsHeadTailAndDrainsProcess() throws Exception {
        // 输出量超过常见管道缓冲区（64KB），验证读取线程持续排空不会死锁
        List<String> command = WINDOWS
                ? List.of("powershell", "-NoProfile", "-NonInteractive", "-Command",
                "1..3000 | ForEach-Object { 'ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789' }")
                : List.of("sh", "-c",
                "i=0; while [ $i -lt 3000 ]; do echo ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789; i=$((i+1)); done");

        ProcessRunner.ProcessResult result = runner.run(command, Duration.ofSeconds(30), 1000);

        assertThat(result.timedOut()).isFalse();
        assertThat(result.ok()).isTrue();
        assertThat(result.output()).startsWith("ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789");
        assertThat(result.output()).endsWith("ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789" + System.lineSeparator());
        assertThat(result.output()).contains("...[output truncated:");
        assertThat(result.output()).contains("chars omitted]...");
        // 保留上限 1000 + 省略标记长度余量
        assertThat(result.output().length()).isLessThan(1000 + 120);
        assertThat(result.output().length()).isGreaterThan(900);
    }

    @Test
    void missingExecutableReturnsFailureResultWithoutCheckedException() {
        ProcessRunner.ProcessResult result = runner.run(
                List.of("hh-definitely-not-a-real-command-xyz-123"), Duration.ofSeconds(5));

        assertThat(result.ok()).isFalse();
        assertThat(result.timedOut()).isFalse();
        assertThat(result.exitCode()).isEqualTo(-1);
        assertThat(result.output()).contains("Failed to start process");
        assertThat(result.durationMs()).isGreaterThanOrEqualTo(0L);
    }

    @Test
    void emptyCommandReturnsFailureResult() {
        ProcessRunner.ProcessResult result = runner.run(List.of(), Duration.ofSeconds(1));

        assertThat(result.ok()).isFalse();
        assertThat(result.timedOut()).isFalse();
        assertThat(result.exitCode()).isEqualTo(-1);
        assertThat(result.output()).contains("Command must not be empty");
    }

    @Test
    void runnerIsThreadSafeForConcurrentRuns() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<ProcessRunner.ProcessResult> first = pool.submit(
                    () -> runner.run(shell("echo first-run"), Duration.ofSeconds(15)));
            Future<ProcessRunner.ProcessResult> second = pool.submit(
                    () -> runner.run(shell("echo second-run"), Duration.ofSeconds(15)));

            ProcessRunner.ProcessResult firstResult = first.get();
            ProcessRunner.ProcessResult secondResult = second.get();
            assertThat(firstResult.ok()).isTrue();
            assertThat(firstResult.output().trim()).isEqualTo("first-run");
            assertThat(secondResult.ok()).isTrue();
            assertThat(secondResult.output().trim()).isEqualTo("second-run");
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void execResultFactoriesAndTruncationAreConsistent() {
        ExecResult success = ExecResult.of(0, "ok", 12L);
        assertThat(success.ok()).isTrue();
        assertThat(success.timedOut()).isFalse();
        assertThat(success.durationMs()).isEqualTo(12L);

        ExecResult failure = ExecResult.of(2, "bad", 5L);
        assertThat(failure.ok()).isFalse();

        ExecResult timeout = ExecResult.timeout(400L, "partial");
        assertThat(timeout.exitCode()).isEqualTo(-1);
        assertThat(timeout.timedOut()).isTrue();
        assertThat(timeout.ok()).isFalse();
        assertThat(timeout.output()).isEqualTo("partial");
        assertThat(timeout.durationMs()).isEqualTo(400L);

        assertThat(ExecResult.truncateOutput(null, 10)).isEmpty();
        assertThat(ExecResult.truncateOutput("short", 10)).isEqualTo("short");
        assertThat(ExecResult.truncateOutput("exactly-10", 10)).isEqualTo("exactly-10");

        String truncated = ExecResult.truncateOutput("0123456789abcdefghij", 10);
        assertThat(truncated).startsWith("01234");
        assertThat(truncated).endsWith("ghij");
        assertThat(truncated).contains("output truncated: 10 chars omitted");
    }
}
