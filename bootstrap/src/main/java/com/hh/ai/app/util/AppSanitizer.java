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
package com.hh.ai.app.util;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Text sanitizer for tool output, run events and persisted error messages.
 *
 * <p>Masks credential-like values, strips host absolute paths that point at the platform
 * workspace and bounds the text length so a single event or error can never carry huge
 * build/console output or secrets.
 */
public final class AppSanitizer {

    private static final Pattern SECRET_ASSIGNMENT = Pattern.compile(
            "(?i)(api[_-]?key|apikey|access[_-]?key|secret|token|satoken|password|passwd|authorization)"
                    + "(\\s*[:=]\\s*)(\"[^\"]*\"|'[^']*'|[^\\s,;\"'}\\]]+)");

    private static final Pattern BEARER = Pattern.compile("(?i)bearer\\s+[A-Za-z0-9._~+/=-]+");

    private static final Pattern SK_KEY = Pattern.compile("\\bsk-[A-Za-z0-9_-]{6,}");

    private static final Pattern KEY_LIKE_LONG = Pattern.compile("\\b[A-Za-z0-9_-]{32,}\\b");

    private static final Pattern WINDOWS_WORKSPACE = Pattern.compile(
            "(?i)[A-Za-z]:\\\\[^\\s\"'<>|]*?(?:hh_coder|workspace)[^\\s\"'<>|]*");

    private static final Pattern UNIX_WORKSPACE = Pattern.compile(
            "/(?:home|users|root|opt|var|tmp|workspace)[^\\s\"'<>|]*?/(?:hh_coder|workspace)[^\\s\"'<>|]*");

    private AppSanitizer() {
    }

    public static String sanitize(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String result = SECRET_ASSIGNMENT.matcher(text).replaceAll("$1$2******");
        result = BEARER.matcher(result).replaceAll("Bearer ******");
        result = SK_KEY.matcher(result).replaceAll("sk-******");
        result = WINDOWS_WORKSPACE.matcher(result).replaceAll("[workspace]");
        result = UNIX_WORKSPACE.matcher(result).replaceAll("[workspace]");
        return result;
    }

    /**
     * Sanitizes, then bounds length. Keeps both head and tail of the content because build
     * errors and stack traces are usually at the end.
     */
    public static String sanitizeAndTruncate(String text, int maxChars) {
        if (text == null) {
            return null;
        }
        String sanitized = sanitize(text);
        return truncate(sanitized, maxChars);
    }

    public static String truncate(String text, int maxChars) {
        if (text == null || text.length() <= maxChars) {
            return text;
        }
        if (maxChars <= 24) {
            return text.substring(0, Math.max(0, maxChars));
        }
        int head = maxChars / 2;
        int tail = maxChars - head - 16;
        return text.substring(0, head) + "\n...(truncated)...\n" + text.substring(text.length() - tail);
    }

    /** Collapses whitespace/newlines into a single line and bounds the length. */
    public static String oneLine(String text, int maxChars) {
        if (text == null) {
            return null;
        }
        String normalized = sanitize(text).replaceAll("\\s+", " ").trim();
        if (normalized.length() <= maxChars) {
            return normalized;
        }
        return normalized.substring(0, Math.max(0, maxChars - 1)) + "…";
    }

    /**
     * Masks long opaque token-like strings too. Used only for data that will be returned to
     * agents or persisted as run error/verification snapshots.
     */
    public static String sanitizeStrict(String text) {
        String result = sanitize(text);
        if (result == null) {
            return null;
        }
        Matcher matcher = KEY_LIKE_LONG.matcher(result);
        return matcher.replaceAll("******");
    }
}
