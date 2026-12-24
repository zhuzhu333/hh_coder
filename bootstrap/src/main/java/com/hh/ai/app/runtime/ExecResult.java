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

/**
 * 容器内命令执行结果。
 *
 * @param exitCode   进程退出码；超时/无法启动时为 -1
 * @param output     合并后的 stdout+stderr 输出（受截断上限约束）
 * @param timedOut   是否因超时被强制终止
 * @param durationMs 执行耗时（毫秒）
 */
public record ExecResult(int exitCode, String output, boolean timedOut, long durationMs) {

    /** 默认输出截断上限：64KB（字符数）。 */
    public static final int DEFAULT_MAX_OUTPUT_CHARS = 64 * 1024;

    /**
     * 是否成功：退出码为 0 且未超时。
     *
     * @return 成功返回 true
     */
    public boolean ok() {
        return exitCode == 0 && !timedOut;
    }

    /**
     * 构造超时结果。
     *
     * @param durationMs 执行耗时
     * @param output     已捕获的输出
     * @return 退出码为 -1、{@code timedOut=true} 的结果
     */
    public static ExecResult timeout(long durationMs, String output) {
        return new ExecResult(-1, output == null ? "" : output, true, durationMs);
    }

    /**
     * 构造普通结果。
     *
     * @param exitCode   退出码
     * @param output     输出
     * @param durationMs 执行耗时
     * @return 执行结果
     */
    public static ExecResult of(int exitCode, String output, long durationMs) {
        return new ExecResult(exitCode, output == null ? "" : output, false, durationMs);
    }

    /**
     * 截断输出：保留头部与尾部并插入省略标记，避免大输出占用内存或刷屏。
     *
     * <p>当长度小于等于上限时原样返回；否则保留前 {@code maxOutputChars / 2} 个字符与末尾其余字符，
     * 中间插入 {@code ...output truncated...} 标记。</p>
     *
     * @param output         原始输出
     * @param maxOutputChars 保留的最大字符数（不含省略标记）；非正数时使用默认上限
     * @return 截断后的输出
     */
    public static String truncateOutput(String output, int maxOutputChars) {
        if (output == null) {
            return "";
        }
        int limit = maxOutputChars > 0 ? maxOutputChars : DEFAULT_MAX_OUTPUT_CHARS;
        if (output.length() <= limit) {
            return output;
        }
        int headLimit = Math.max(1, limit / 2);
        int tailLimit = Math.max(0, limit - headLimit);
        String head = output.substring(0, headLimit);
        String tail = tailLimit == 0 ? "" : output.substring(output.length() - tailLimit);
        long omitted = (long) output.length() - head.length() - tail.length();
        return head + truncationMarker(omitted) + tail;
    }

    static String truncationMarker(long omittedChars) {
        return "\n...[output truncated: " + omittedChars + " chars omitted]...\n";
    }
}
