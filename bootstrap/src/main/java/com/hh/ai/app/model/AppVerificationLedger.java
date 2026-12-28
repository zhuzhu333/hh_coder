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
package com.hh.ai.app.model;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Per-run verification evidence and result cache shared by the builder tools, the platform
 * gate and the run coordinator. All keys are source-tree fingerprints computed by the
 * platform, so cached entries automatically become stale as soon as the agent edits a file.
 *
 * <p>The ledger is intentionally scoped to one run: nothing is reused across runs, and an
 * empty/unknown fingerprint never participates in caching (so a failed fingerprint computation
 * degrades to always verifying).</p>
 */
public final class AppVerificationLedger {

    private String fullBuildFp;
    private BuildResult fullBuild;
    private String fastBuildFp;
    private BuildResult fastBuild;
    private String typecheckFp;
    private BuildResult typecheck;
    private String consoleFp;
    private int consoleWaitMs;
    private ConsoleResult console;
    private String screenshotKey;
    private String screenshotFp;
    private ScreenshotCapture screenshot;
    private String lastScreenshotFp;
    private String lastInteractionFp;
    private String lastFailureFp;
    private int repairFailures;
    private int verifyAttempts;
    private int gateRuns;
    private int gateBuildReused;
    private int gateConsoleReused;
    private int gateRepairRounds;
    private int autoContinueRounds;
    private boolean evidenceNudged;
    private int eventDeltasMerged;
    private int eventDeltaFlushes;
    private long toolCallCount;
    private long toolDurationMs;
    private final Map<String, Integer> toolCalls = new LinkedHashMap<>();
    private final Map<String, Long> toolDurationsMs = new LinkedHashMap<>();
    private final long startedAt = System.currentTimeMillis();

    private static boolean cacheable(String fingerprint) {
        return fingerprint != null && !fingerprint.isBlank();
    }

    // ------------------------------------------------------------------
    // Build / typecheck cache
    // ------------------------------------------------------------------

    public synchronized BuildResult cachedFullBuild(String fingerprint) {
        return cacheable(fingerprint) && fingerprint.equals(fullBuildFp) ? fullBuild : null;
    }

    public synchronized BuildResult cachedFastBuild(String fingerprint) {
        return cacheable(fingerprint) && fingerprint.equals(fastBuildFp) ? fastBuild : null;
    }

    public synchronized BuildResult cachedTypecheck(String fingerprint) {
        return cacheable(fingerprint) && fingerprint.equals(typecheckFp) ? typecheck : null;
    }

    public synchronized void recordFullBuild(String fingerprint, BuildResult result) {
        if (cacheable(fingerprint) && result != null) {
            fullBuildFp = fingerprint;
            fullBuild = result;
        }
    }

    public synchronized void recordFastBuild(String fingerprint, BuildResult result) {
        if (cacheable(fingerprint) && result != null) {
            fastBuildFp = fingerprint;
            fastBuild = result;
        }
    }

    public synchronized void recordTypecheck(String fingerprint, BuildResult result) {
        if (cacheable(fingerprint) && result != null) {
            typecheckFp = fingerprint;
            typecheck = result;
        }
    }

    public synchronized BuildResult fullBuildForFingerprint(String fingerprint) {
        return cacheable(fingerprint) && fingerprint.equals(fullBuildFp) ? fullBuild : null;
    }

    public synchronized boolean hasSuccessfulFullBuild(String fingerprint) {
        BuildResult result = fullBuildForFingerprint(fingerprint);
        return result != null && result.ok();
    }

    // ------------------------------------------------------------------
    // Browser console cache
    // ------------------------------------------------------------------

    public synchronized ConsoleResult cachedConsole(String fingerprint, int waitMs) {
        return cacheable(fingerprint) && fingerprint.equals(consoleFp) && waitMs == consoleWaitMs
                ? console : null;
    }

    public synchronized void recordConsole(String fingerprint, int waitMs, ConsoleResult result) {
        if (cacheable(fingerprint) && result != null) {
            consoleFp = fingerprint;
            consoleWaitMs = waitMs;
            console = result;
        }
    }

    /**
     * Console check result for the current source fingerprint when it waited at least
     * {@code minWaitMs}. Used by the final gate to reuse a fresh check without weakening the
     * settle-time requirement.
     */
    public synchronized ConsoleResult consoleForFingerprint(String fingerprint, int minWaitMs) {
        if (!cacheable(fingerprint) || !fingerprint.equals(consoleFp) || console == null) {
            return null;
        }
        return consoleWaitMs >= minWaitMs ? console : null;
    }

    public synchronized ConsoleResult anyConsoleForFingerprint(String fingerprint) {
        return cacheable(fingerprint) && fingerprint.equals(consoleFp) ? console : null;
    }

    // ------------------------------------------------------------------
    // Screenshot / interaction evidence
    // ------------------------------------------------------------------

    public synchronized ScreenshotCapture cachedScreenshot(String fingerprint, String key) {
        return cacheable(fingerprint) && fingerprint.equals(screenshotFp) && key != null
                && key.equals(screenshotKey) ? screenshot : null;
    }

    public synchronized void recordScreenshot(String fingerprint, String key, ScreenshotCapture capture) {
        if (capture == null) {
            return;
        }
        lastScreenshotFp = cacheable(fingerprint) ? fingerprint : null;
        if (cacheable(fingerprint) && key != null) {
            screenshotFp = fingerprint;
            screenshotKey = key;
            screenshot = capture;
        }
    }

    public synchronized boolean hasScreenshotForFingerprint(String fingerprint) {
        return cacheable(fingerprint) && fingerprint.equals(lastScreenshotFp);
    }

    public synchronized void recordInteraction(String fingerprint) {
        if (cacheable(fingerprint)) {
            lastInteractionFp = fingerprint;
        }
    }

    public synchronized boolean hasInteractionForFingerprint(String fingerprint) {
        return cacheable(fingerprint) && fingerprint.equals(lastInteractionFp);
    }

    // ------------------------------------------------------------------
    // Repair failures / attempts
    // ------------------------------------------------------------------

    public synchronized int nextVerifyAttempt() {
        return ++verifyAttempts;
    }

    public synchronized int verifyAttempts() {
        return verifyAttempts;
    }

    public synchronized int repairFailures() {
        return repairFailures;
    }

    /**
     * Counts a build failure against the repair budget only when the source fingerprint differs
     * from the previous failure (or is unavailable). Retrying the same unchanged source does
     * not consume repair rounds.
     */
    public synchronized int registerFailure(String fingerprint) {
        if (!cacheable(fingerprint)) {
            repairFailures++;
        } else if (!fingerprint.equals(lastFailureFp)) {
            repairFailures++;
            lastFailureFp = fingerprint;
        }
        return repairFailures;
    }

    // ------------------------------------------------------------------
    // Gate / continuation counters
    // ------------------------------------------------------------------

    public synchronized void recordGate(boolean buildReused, boolean consoleReused) {
        gateRuns++;
        if (buildReused) {
            gateBuildReused++;
        }
        if (consoleReused) {
            gateConsoleReused++;
        }
    }

    public synchronized int gateRepairRounds() {
        return gateRepairRounds;
    }

    public synchronized int incrementGateRepairRounds() {
        return ++gateRepairRounds;
    }

    public synchronized int autoContinueRounds() {
        return autoContinueRounds;
    }

    public synchronized int incrementAutoContinueRounds() {
        return ++autoContinueRounds;
    }

    public synchronized boolean evidenceNudged() {
        return evidenceNudged;
    }

    public synchronized void markEvidenceNudged() {
        evidenceNudged = true;
    }

    // ------------------------------------------------------------------
    // Event / tool metrics
    // ------------------------------------------------------------------

    public synchronized void recordTextDeltaMerged() {
        eventDeltasMerged++;
    }

    public synchronized void recordTextDeltaFlush() {
        eventDeltaFlushes++;
    }

    public synchronized void recordToolCall(String name, long durationMs) {
        if (name == null) {
            return;
        }
        toolCallCount++;
        toolDurationMs += Math.max(0L, durationMs);
        toolCalls.merge(name, 1, Integer::sum);
        toolDurationsMs.merge(name, Math.max(0L, durationMs), Long::sum);
    }

    public synchronized Map<String, Object> snapshotMetrics() {
        Map<String, Object> metrics = new LinkedHashMap<>();
        metrics.put("durationMs", Math.max(0L, System.currentTimeMillis() - startedAt));
        metrics.put("toolCallsTotal", toolCallCount);
        metrics.put("toolDurationMsTotal", toolDurationMs);
        metrics.put("toolCallsByName", new LinkedHashMap<>(toolCalls));
        metrics.put("toolDurationMsByName", new LinkedHashMap<>(toolDurationsMs));
        metrics.put("verifyAttempts", verifyAttempts);
        metrics.put("repairFailures", repairFailures);
        metrics.put("gateRuns", gateRuns);
        metrics.put("gateBuildReused", gateBuildReused);
        metrics.put("gateConsoleReused", gateConsoleReused);
        metrics.put("gateRepairRounds", gateRepairRounds);
        metrics.put("autoContinueRounds", autoContinueRounds);
        metrics.put("eventDeltasMerged", eventDeltasMerged);
        metrics.put("eventDeltaFlushes", eventDeltaFlushes);
        metrics.put("screenshotFingerprintFresh", lastScreenshotFp != null);
        metrics.put("interactionFingerprintFresh", lastInteractionFp != null);
        return metrics;
    }
}
