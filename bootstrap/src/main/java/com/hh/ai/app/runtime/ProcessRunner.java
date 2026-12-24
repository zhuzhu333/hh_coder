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

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * 轻量外部进程执行器：独立读取线程 + 超时强杀 + 有界输出。
 *
 * <p>无状态、线程安全；不抛受检异常，启动失败/超时以 {@link ProcessResult} 体现。
 * stderr 合并到 stdout（{@code redirectErrorStream(true)}），由独立线程持续读取，
 * 避免子进程写满管道导致死锁；输出超过上限时丢弃中间部分并保留头尾与省略标记。</p>
 */
public class ProcessRunner {

    /** 默认输出上限（字符数）。 */
    public static final int DEFAULT_MAX_OUTPUT_CHARS = ExecResult.DEFAULT_MAX_OUTPUT_CHARS;

    /** 进程结束/强杀后等待读取线程收尾的最长时间。 */
    private static final long READER_JOIN_TIMEOUT_MS = 5000L;

    /** 强杀后等待进程真正退出的时间。 */
    private static final long FORCE_KILL_WAIT_MS = 5000L;

    /**
     * 进程执行结果。
     *
     * @param exitCode   退出码；超时/启动失败/被中断时为 -1
     * @param output     合并后的输出（已截断）
     * @param timedOut   是否超时或被中断强制终止
     * @param durationMs 执行耗时（毫秒）
     */
    public record ProcessResult(int exitCode, String output, boolean timedOut, long durationMs) {

        /**
         * 是否成功：退出码为 0 且未超时。
         *
         * @return 成功返回 true
         */
        public boolean ok() {
            return exitCode == 0 && !timedOut;
        }

        /**
         * 转换为容器命令执行结果。
         *
         * @return {@link ExecResult}
         */
        public ExecResult toExecResult() {
            return timedOut
                    ? ExecResult.timeout(durationMs, output)
                    : ExecResult.of(exitCode, output, durationMs);
        }
    }

    /**
     * 执行命令（默认 64KB 输出上限）。
     *
     * @param command 命令及参数（第一个元素为可执行文件/命令名）
     * @param timeout 超时；null 或非正数表示不设超时
     * @return 执行结果
     */
    public ProcessResult run(List<String> command, Duration timeout) {
        return run(command, timeout, DEFAULT_MAX_OUTPUT_CHARS);
    }

    /**
     * 执行命令。
     *
     * @param command        命令及参数（第一个元素为可执行文件/命令名）
     * @param timeout        超时；null 或非正数表示不设超时
     * @param maxOutputChars 保留的最大输出字符数；非正数使用默认值
     * @return 执行结果（不会抛出受检异常；无法启动时 exitCode=-1 且 output 含原因）
     */
    public ProcessResult run(List<String> command, Duration timeout, int maxOutputChars) {
        long startNanos = System.nanoTime();
        List<String> argv = new ArrayList<>();
        if (command != null) {
            for (String arg : command) {
                if (arg != null) {
                    argv.add(arg);
                }
            }
        }
        if (argv.isEmpty()) {
            return new ProcessResult(-1, "Command must not be empty", false, elapsedMs(startNanos));
        }
        int limit = maxOutputChars > 0 ? maxOutputChars : DEFAULT_MAX_OUTPUT_CHARS;
        Process process;
        try {
            ProcessBuilder builder = new ProcessBuilder(argv);
            builder.redirectErrorStream(true);
            process = builder.start();
        } catch (IOException | RuntimeException ex) {
            return new ProcessResult(-1, "Failed to start process: " + describe(ex), false, elapsedMs(startNanos));
        }
        BoundedOutput capture = new BoundedOutput(limit);
        Thread reader = new Thread(() -> drain(process, capture), "hh-process-reader");
        reader.setDaemon(true);
        reader.start();
        closeQuietly(process.getOutputStream());

        boolean timedOut = false;
        boolean interrupted = false;
        try {
            boolean finished;
            if (timeout == null || timeout.isZero() || timeout.isNegative()) {
                process.waitFor();
                finished = true;
            } else {
                finished = process.waitFor(timeout.toNanos(), TimeUnit.NANOSECONDS);
            }
            if (!finished) {
                timedOut = true;
                process.destroyForcibly();
                awaitForcedExit(process);
            }
        } catch (InterruptedException ex) {
            interrupted = true;
            timedOut = true;
            process.destroyForcibly();
            awaitForcedExit(process);
            Thread.currentThread().interrupt();
        }
        joinReader(process, reader);

        long durationMs = elapsedMs(startNanos);
        int exitCode = -1;
        if (!timedOut) {
            try {
                exitCode = process.exitValue();
            } catch (IllegalThreadStateException ex) {
                exitCode = -1;
            }
        }
        String output = capture.text();
        if (interrupted) {
            output = output.isEmpty() ? "[interrupted]" : output + "\n[interrupted]";
        }
        return new ProcessResult(exitCode, output, timedOut, durationMs);
    }

    private static void drain(Process process, BoundedOutput capture) {
        try (Reader reader = new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8)) {
            char[] buffer = new char[4096];
            int read;
            while ((read = reader.read(buffer)) != -1) {
                capture.append(buffer, 0, read);
            }
        } catch (IOException ignored) {
            // 进程被强杀或流被关闭：已读取到的输出仍保留
        }
    }

    private static void awaitForcedExit(Process process) {
        try {
            process.waitFor(FORCE_KILL_WAIT_MS, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
    }

    private static void joinReader(Process process, Thread reader) {
        try {
            reader.join(READER_JOIN_TIMEOUT_MS);
            if (reader.isAlive()) {
                closeQuietly(process.getInputStream());
                reader.join(500L);
            }
        } catch (InterruptedException ex) {
            closeQuietly(process.getInputStream());
            Thread.currentThread().interrupt();
        }
        if (reader.isAlive()) {
            reader.interrupt();
        }
    }

    private static void closeQuietly(AutoCloseable closeable) {
        try {
            closeable.close();
        } catch (Exception ignored) {
            // ignore
        }
    }

    private static long elapsedMs(long startNanos) {
        return Math.max(0L, TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos));
    }

    private static String describe(Throwable ex) {
        String message = ex.getMessage();
        String type = ex.getClass().getSimpleName();
        if (message == null || message.isBlank()) {
            return type;
        }
        return type + ": " + message;
    }

    /**
     * 有界输出收集器：保留头部，滚动保留尾部；超出上限时用省略标记连接。
     */
    private static final class BoundedOutput {

        private final int headLimit;
        private final int tailLimit;
        private final StringBuilder head;
        private final char[] tail;
        private int tailStart;
        private int tailSize;
        private long totalChars;

        private BoundedOutput(int maxChars) {
            this.headLimit = Math.max(1, maxChars / 2);
            this.tailLimit = Math.max(0, maxChars - headLimit);
            this.head = new StringBuilder(Math.min(headLimit, 8192));
            this.tail = new char[tailLimit];
        }

        private void append(char[] buffer, int offset, int length) {
            totalChars += length;
            int pos = offset;
            int remaining = length;
            if (head.length() < headLimit && remaining > 0) {
                int take = Math.min(remaining, headLimit - head.length());
                head.append(buffer, pos, take);
                pos += take;
                remaining -= take;
            }
            if (tailLimit == 0) {
                return;
            }
            while (remaining > 0) {
                char c = buffer[pos++];
                remaining--;
                if (tailSize < tailLimit) {
                    tail[(tailStart + tailSize) % tailLimit] = c;
                    tailSize++;
                } else {
                    tail[tailStart] = c;
                    tailStart = (tailStart + 1) % tailLimit;
                }
            }
        }

        private String text() {
            StringBuilder tailText = new StringBuilder(tailSize);
            if (tailLimit > 0) {
                for (int i = 0; i < tailSize; i++) {
                    tailText.append(tail[(tailStart + i) % tailLimit]);
                }
            }
            long kept = (long) head.length() + tailSize;
            long omitted = totalChars - kept;
            if (omitted <= 0) {
                return head.append(tailText).toString();
            }
            return head + ExecResult.truncationMarker(omitted) + tailText;
        }
    }
}
