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
package com.hh.ai.app.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hh.ai.app.config.AppProperties;
import com.hh.ai.app.config.AppRecoveryRunner;
import com.hh.ai.app.dao.entity.AppTemplateDO;
import com.hh.ai.app.dao.entity.AppTemplatePreviewDO;
import com.hh.ai.app.dao.mapper.AppTemplateMapper;
import com.hh.ai.app.dao.mapper.AppTemplatePreviewMapper;
import com.hh.ai.app.enums.AppConstants;
import com.hh.ai.app.enums.AppErrorCode;
import com.hh.ai.app.support.AppSnapshotSupport;
import com.hh.ai.app.support.SnapshotResult;
import com.hh.ai.config.WorkspaceProperties;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Real end-to-end backend integration for the template experience preview (T3): Spring Boot
 * context + real PostgreSQL + real Redis + real snapshots/workspaces on disk + real HTTP +
 * real Docker containers ({@code hh-tpl-*}) and volumes.
 *
 * <p>Enabled only with {@code HH_DOCKER_TESTS=true} so a plain {@code mvn test} stays hermetic.
 * Everything runs against the shared {@code hh_coder} database/Redis on unique {@code itbt-*}
 * users/templates/apps and cleans up only its own rows, workspace/snapshot/template directories,
 * Docker containers/volumes and tokens; pre-existing templates (e.g. {@code 2136342175481602050})
 * and non-test {@code _template_previews} directories are never touched.</p>
 *
 * <p>What is real here: schema/migrations, template snapshot save flow ({@code POST /apps} +
 * {@code POST /apps/{id}/templates}), snapshot restore, {@code npm ci} + dev-server startup
 * inside the runtime container, health polling, capacity/LRU, idle cleanup, startup
 * reconciliation, template preview REST endpoints, auth and Sa-Token login. What is stubbed:
 * {@link AppRecoveryRunner} is replaced with a Mockito double so context startup does not
 * reconcile OTHER rows in the shared database; the recovery logic itself is exercised directly
 * via {@link AppTemplatePreviewService#reconcileOnStartup()}.</p>
 *
 * <p>The fixture templates use a lightweight but real Node HTTP app (package.json +
 * package-lock.json + server.js with a unique marker) so the full preview pipeline — tar.gz
 * snapshot, restore, {@code npm ci}/lock-hash skip, {@code npm run dev}, 127.0.0.1 port mapping,
 * health check and HTTP page — is real and deterministic without a multi-minute Vite install
 * per eviction scenario. Templates are created through the real "save app version as template"
 * flow ({@code POST /apps/{appId}/templates}) so snapshots/thumbnails/source links are authentic.</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"hh.app.cleanup-interval=PT12H"})
@EnabledIfEnvironmentVariable(named = "HH_DOCKER_TESTS", matches = "true")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class AppTemplatePreviewIntegrationTest {

    private static final String RUNTIME_IMAGE = "hh-coder-app-runtime:local";
    private static final String PASSWORD = "ItPass123!";
    private static final ObjectMapper JSON = new ObjectMapper();

    private static final String A020012_MESSAGE = "模板暂不可用：模板快照缺失或已损坏";
    private static final String TRANSIENT_HEALTH_MESSAGE = "模板预览健康检查失败，请点击重试恢复";
    private static final String TRANSIENT_START_TIMEOUT_MESSAGE = "模板预览启动超时，请点击重试";
    private static final String MAIN_MARKER_PREFIX = "ITBT_MAIN_MARKER_";

    /** Cold npm ci in the runtime image can take minutes; keep generous startup/terminal waits. */
    private static final long START_TIMEOUT_MILLIS = 360_000L;
    private static final long TERMINAL_TIMEOUT_MILLIS = 90_000L;

    /** 1x1 transparent PNG for template thumbnails (used as a deterministic fallback). */
    private static final byte[] TINY_PNG = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==");

    @LocalServerPort
    private int port;

    @Autowired
    private AppTemplatePreviewService previewService;
    @Autowired
    private AppTemplateService templateService;
    @Autowired
    private AppPreviewService appPreviewService;
    @Autowired
    private AppSnapshotSupport snapshotSupport;
    @Autowired
    private AppTemplateMapper templateMapper;
    @Autowired
    private AppTemplatePreviewMapper previewMapper;
    @Autowired
    private WorkspaceProperties workspaceProperties;
    @Autowired
    private AppProperties appProperties;
    @Autowired
    private JdbcTemplate jdbc;

    /**
     * See class Javadoc: prevents startup reconciliation from mutating other sessions' rows in
     * the shared dev database; reconciliation is invoked explicitly by the recovery test.
     */
    @MockitoBean
    private AppRecoveryRunner appRecoveryRunner;

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .version(HttpClient.Version.HTTP_1_1)
            .build();
    private final List<String> createdAppIds = new ArrayList<>();
    private final Map<String, String> trackedTemplates = new LinkedHashMap<>();
    private final List<String> orphanContainerNames = new ArrayList<>();
    private final List<Path> orphanPreviewDirs = new ArrayList<>();

    private Path projectRoot;
    private String suffix;
    private String usernameA;
    private String usernameB;
    private String userAId;
    private String userBId;
    private String tokenA;
    private String tokenB;

    private boolean fixturesReady;
    private String seedTemplateId;
    private String sourceAppId;
    private Integer sourcePreviewPort;
    private String mainTemplateId;
    private String mainTemplateName;
    private String mainTreeHash;
    private String mainMarker;
    private Path mainSnapshotFile;
    private Path mainThumbnailFile;

    // ==================================================================
    // lifecycle
    // ==================================================================

    @BeforeAll
    void prepareUsers() throws IOException {
        projectRoot = Files.createTempDirectory("itbt-tpl-projects-");
        suffix = Long.toString(System.nanoTime(), 36).toLowerCase(Locale.ROOT);
        usernameA = "itbt_tpl_a_" + suffix;
        usernameB = "itbt_tpl_b_" + suffix;
        userAId = "itbt-tpl-a-" + suffix;
        userBId = "itbt-tpl-b-" + suffix;
        jdbc.update("INSERT INTO t_user (id, username, password, role, deleted) VALUES (?, ?, ?, ?, 0)",
                userAId, usernameA, PASSWORD, "user");
        jdbc.update("INSERT INTO t_user (id, username, password, role, deleted) VALUES (?, ?, ?, ?, 0)",
                userBId, usernameB, PASSWORD, "user");
        insertDefaultModel(userAId, "a");
        insertDefaultModel(userBId, "b");
        tokenA = login(usernameA, PASSWORD);
        tokenB = login(usernameB, PASSWORD);
        assertThat(tokenA).isNotBlank();
        assertThat(tokenB).isNotBlank();
    }

    @AfterAll
    void cleanUp() {
        try {
            if (tokenA != null) {
                post("/auth/logout", tokenA, null);
            }
            if (tokenB != null) {
                post("/auth/logout", tokenB, null);
            }
        } catch (RuntimeException ignored) {
            // best-effort token cleanup
        }
        for (String appId : createdAppIds) {
            runProcess(30, "docker", "rm", "-f", "hh-app-" + appId);
            runProcess(30, "docker", "volume", "rm", "-f", "hh-app-" + appId + "-modules");
        }
        for (String name : orphanContainerNames) {
            runProcess(30, "docker", "rm", "-f", name);
        }
        for (Map.Entry<String, String> entry : trackedTemplates.entrySet()) {
            String templateId = entry.getKey();
            String userId = entry.getValue();
            runProcess(30, "docker", "rm", "-f", "hh-tpl-" + templateId);
            runProcess(30, "docker", "volume", "rm", "-f", "hh-tpl-" + templateId + "-modules");
            deleteRecursively(previewService.previewRoot().resolve(templateId));
            deleteRecursively(templateService.templateRoot().resolve(userId).resolve(templateId));
            deleteQuietly(templateService.templateSnapshotFile(userId, templateId));
            try {
                jdbc.update("DELETE FROM t_app_template_preview WHERE template_id = ?", templateId);
            } catch (RuntimeException ignored) {
                // best-effort DB cleanup
            }
            try {
                jdbc.update("DELETE FROM t_app_template WHERE id = ?", templateId);
            } catch (RuntimeException ignored) {
                // best-effort DB cleanup
            }
        }
        for (Path dir : orphanPreviewDirs) {
            deleteRecursively(dir);
        }
        // Sweep only our own test-prefixed/orphan containers, never foreign template previews.
        try {
            ProcessResult ps = runProcess(30, "docker", "ps", "-a",
                    "--filter", "label=hh.app.kind=template-preview", "--format", "{{.Names}}");
            for (String name : nonEmptyLines(ps.output())) {
                if (name.startsWith("hh-tpl-itbt-")) {
                    runProcess(30, "docker", "rm", "-f", name);
                    runProcess(30, "docker", "volume", "rm", "-f", name + "-modules");
                }
            }
        } catch (RuntimeException ignored) {
            // best-effort container cleanup
        }
        try {
            jdbc.update("DELETE FROM t_app_run_event WHERE app_id IN (SELECT id FROM t_chat_room WHERE owner_id IN (?, ?)) "
                            + "OR run_id IN (SELECT r.id FROM t_app_run r JOIN t_chat_room c ON r.room_id = c.id "
                            + "WHERE c.owner_id IN (?, ?))",
                    userAId, userBId, userAId, userBId);
            jdbc.update("DELETE FROM t_app_run WHERE room_id IN (SELECT id FROM t_chat_room WHERE owner_id IN (?, ?))",
                    userAId, userBId);
            jdbc.update("DELETE FROM t_app_version WHERE room_id IN (SELECT id FROM t_chat_room WHERE owner_id IN (?, ?))",
                    userAId, userBId);
            jdbc.update("DELETE FROM t_app_preview WHERE room_id IN (SELECT id FROM t_chat_room WHERE owner_id IN (?, ?))",
                    userAId, userBId);
            jdbc.update("DELETE FROM t_app_template_preview WHERE template_id LIKE ?", "itbt-tpl-" + suffix + "%");
            jdbc.update("DELETE FROM t_app_template WHERE user_id IN (?, ?)", userAId, userBId);
            jdbc.update("DELETE FROM t_chat_message WHERE room_id IN (SELECT id FROM t_chat_room WHERE owner_id IN (?, ?))",
                    userAId, userBId);
            jdbc.update("DELETE FROM t_chat_room WHERE owner_id IN (?, ?)", userAId, userBId);
            jdbc.update("DELETE FROM t_agent WHERE user_id IN (?, ?)", userAId, userBId);
            jdbc.update("DELETE FROM t_model_config WHERE user_id IN (?, ?)", userAId, userBId);
            jdbc.update("DELETE FROM t_user WHERE id IN (?, ?)", userAId, userBId);
        } catch (RuntimeException ex) {
            System.err.println("[AppTemplatePreviewIntegrationTest] DB cleanup issue: " + ex.getMessage());
        }
        deleteRecursivelyWithRetry(workspaceProperties.basePath().resolve(userAId));
        deleteRecursivelyWithRetry(workspaceProperties.basePath().resolve(userBId));
        Path snapshots = appProperties.snapshotRoot(workspaceProperties.basePath());
        deleteRecursivelyWithRetry(snapshots.resolve(userAId));
        deleteRecursivelyWithRetry(snapshots.resolve(userBId));
        deleteRecursivelyWithRetry(snapshots.resolve("_templates").resolve(userAId));
        deleteRecursivelyWithRetry(snapshots.resolve("_templates").resolve(userBId));
        deleteRecursivelyWithRetry(templateService.templateRoot().resolve(userAId));
        deleteRecursivelyWithRetry(templateService.templateRoot().resolve(userBId));
        deleteRecursivelyWithRetry(projectRoot);
    }

    // ==================================================================
    // 1. real fixture: app from a real snapshot -> save as template (snapshot + thumbnail)
    // ==================================================================

    @Test
    @Order(1)
    void createSourceAppAndMainTemplateFromRealSavedSnapshot() throws Exception {
        Assumptions.assumeTrue(dockerImageExists(),
                "runtime image " + RUNTIME_IMAGE + " is not built; template preview integration assertions skipped");

        // A real snapshot (AppSnapshotSupport.createSnapshot) with a unique marker page, so the
        // later preview page assertion proves the snapshot content is what is being served.
        mainMarker = MAIN_MARKER_PREFIX + suffix;
        DirectTemplate seed = createDirectTemplate(userAId, "ITBT 种子模板", "seed", mainMarker);
        seedTemplateId = seed.templateId();

        // Real "use template" app creation: restore snapshot -> v0 snapshot -> app preview container.
        JsonNode created = createApp(tokenA, "ITBT 来源应用", seedTemplateId);
        sourceAppId = created.path("appId").asText();
        assertThat(sourceAppId).isNotBlank();
        assertThat(created.path("template").asText()).isEqualTo(seedTemplateId);
        assertThat(created.path("versionNo").asInt()).isZero();
        assertThat(created.path("versionId").asText()).isNotBlank();
        JsonNode sourcePreview = created.path("preview");
        assertThat(sourcePreview.path("status").asText())
                .as("source app preview must be RUNNING: %s", truncate(created.toString()))
                .isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        sourcePreviewPort = sourcePreview.path("port").asInt();
        assertThat(sourcePreviewPort).isBetween(appProperties.getPreviewPortMin(), appProperties.getPreviewPortMax());
        assertThat(sourcePreview.path("url").asText()).isEqualTo("http://127.0.0.1:" + sourcePreviewPort);
        assertThat(containerRunning("hh-app-" + sourceAppId)).isTrue();

        // Real "save app version as template" flow.
        HttpResult saved = post("/apps/" + sourceAppId + "/templates", tokenA, "{\"name\":\"ITBT 主模板\"}");
        assertThat(saved.status()).isEqualTo(200);
        JsonNode savedBody = json(saved);
        assertThat(savedBody.path("code").asText()).as("save template body=%s", truncate(saved.body())).isEqualTo("0");
        JsonNode templateData = savedBody.path("data");
        mainTemplateId = templateData.path("id").asText();
        mainTemplateName = templateData.path("name").asText();
        assertThat(mainTemplateId).isNotBlank();
        assertThat(mainTemplateName).isEqualTo("ITBT 主模板");
        assertThat(templateData.path("sourceAppId").asText()).isEqualTo(sourceAppId);
        assertThat(templateData.path("sourceVersionNo").asInt()).isZero();
        trackTemplate(userAId, mainTemplateId);

        // The in-container screenshot may fail in constrained environments; fall back to a valid
        // PNG so the "deleting the source app never removes the thumbnail" contract is verifiable.
        ensureTemplateThumbnail(userAId, mainTemplateId);

        Map<String, Object> templateRow = one("SELECT id, user_id, name, source_app_id, snapshot_path, tree_hash, "
                + "file_count, size_bytes, thumbnail_path FROM t_app_template WHERE id = ?", mainTemplateId);
        assertThat(templateRow.get("user_id")).isEqualTo(userAId);
        assertThat(templateRow.get("name")).isEqualTo(mainTemplateName);
        assertThat(templateRow.get("source_app_id")).isEqualTo(sourceAppId);
        mainTreeHash = (String) templateRow.get("tree_hash");
        assertThat(mainTreeHash).matches("[0-9a-f]{64}");
        assertThat(mainTreeHash).as("template content equals the saved app version snapshot").isEqualTo(seed.treeHash());
        assertThat(number(templateRow, "file_count")).isGreaterThanOrEqualTo(3);
        assertThat(((Number) templateRow.get("size_bytes")).longValue()).isPositive();
        String snapshotPath = (String) templateRow.get("snapshot_path");
        assertThat(snapshotPath).isEqualTo("_templates/" + userAId + "/" + mainTemplateId + ".tar.gz");
        mainSnapshotFile = appProperties.snapshotRoot(workspaceProperties.basePath())
                .resolve(snapshotPath).normalize();
        assertThat(mainSnapshotFile).isRegularFile();
        assertThat(Files.size(mainSnapshotFile)).isPositive();
        String thumbnailPath = (String) templateRow.get("thumbnail_path");
        assertThat(thumbnailPath).isEqualTo(userAId + "/" + mainTemplateId + "/thumbnail.png");
        mainThumbnailFile = templateService.templateRoot().resolve(thumbnailPath).normalize();
        assertThat(mainThumbnailFile).isRegularFile();

        // No preview state exists yet: the experience page has not been opened.
        assertThat(count("SELECT count(*) FROM t_app_template_preview WHERE template_id = ?", mainTemplateId)).isZero();
        assertThat(containerExists("hh-tpl-" + mainTemplateId)).isFalse();
        assertThat(previewService.previewOutput(mainTemplateId)).doesNotExist();

        // Detail + thumbnail endpoints serve the experience page metadata.
        JsonNode detail = json(get("/app-templates/" + mainTemplateId, tokenA));
        assertThat(detail.path("code").asText()).isEqualTo("0");
        JsonNode detailData = detail.path("data");
        assertThat(detailData.path("id").asText()).isEqualTo(mainTemplateId);
        assertThat(detailData.path("name").asText()).isEqualTo(mainTemplateName);
        assertThat(detailData.path("sourceAppId").asText()).isEqualTo(sourceAppId);
        assertThat(detailData.path("sourceAppName").asText()).isEqualTo("ITBT 来源应用");
        assertThat(detailData.path("sourceVersionNo").asInt()).isZero();
        assertThat(detailData.path("fileCount").asInt()).isGreaterThanOrEqualTo(3);
        assertThat(detailData.path("hasThumbnail").asBoolean()).isTrue();
        HttpResult thumbnail = get("/app-templates/" + mainTemplateId + "/thumbnail", tokenA);
        assertThat(thumbnail.status()).isEqualTo(200);
        assertThat(thumbnail.headers().firstValue("content-type").orElse("")).contains("image/png");

        fixturesReady = true;
    }

    // ==================================================================
    // 2. ownership isolation + auth: A020011 without any row/container/port leak
    // ==================================================================

    @Test
    @Order(2)
    void ownershipIsolationAndAuthenticationProtectTemplatePreview() {
        assumeFixtures();
        // Detail endpoint: A020011 for a foreign template (no-store is only required on /preview).
        HttpResult foreignDetail = get("/app-templates/" + mainTemplateId, tokenB);
        assertThat(foreignDetail.status()).isEqualTo(200);
        JsonNode foreignDetailBody = json(foreignDetail);
        assertThat(foreignDetailBody.path("code").asText())
                .as("detail body=%s", truncate(foreignDetail.body()))
                .isEqualTo(AppErrorCode.APP_TEMPLATE_NOT_FOUND.code());
        assertThat(foreignDetailBody.path("message").asText()).isEqualTo("应用模板不存在或无权访问");
        assertThat(foreignDetailBody.path("data").isNull() || foreignDetailBody.path("data").isMissingNode()).isTrue();

        // Preview endpoints (ensure + read-only): A020011 and Cache-Control: no-store.
        List<String> forbidden = List.of(
                "/app-templates/" + mainTemplateId + "/preview",
                "/app-templates/" + mainTemplateId + "/preview?refresh=false");
        for (String path : forbidden) {
            HttpResult result = get(path, tokenB);
            assertThat(result.status()).as("%s HTTP status", path).isEqualTo(200);
            assertThat(result.headers().firstValue("cache-control").orElse(""))
                    .as("%s must be no-store", path).contains("no-store");
            JsonNode body = json(result);
            assertThat(body.path("code").asText()).as("%s body=%s", path, truncate(result.body()))
                    .isEqualTo(AppErrorCode.APP_TEMPLATE_NOT_FOUND.code());
            assertThat(body.path("message").asText()).isEqualTo("应用模板不存在或无权访问");
            assertThat(body.path("data").isNull() || body.path("data").isMissingNode()).isTrue();
        }
        // No preview row, container, port or workspace may be created for user B's attempts.
        assertThat(count("SELECT count(*) FROM t_app_template_preview WHERE template_id = ?", mainTemplateId)).isZero();
        assertThat(containerExists("hh-tpl-" + mainTemplateId)).isFalse();
        assertThat(previewService.previewOutput(mainTemplateId)).doesNotExist();

        // Unauthenticated calls are rejected with HTTP 401 + A000401 and create nothing.
        HttpResult unauth = get("/app-templates/" + mainTemplateId + "/preview", null);
        assertThat(unauth.status()).isEqualTo(401);
        JsonNode unauthBody = json(unauth);
        assertThat(unauthBody.path("code").asText()).isEqualTo("A000401");
        assertThat(unauthBody.path("data").isNull() || unauthBody.path("data").isMissingNode()).isTrue();
        assertThat(count("SELECT count(*) FROM t_app_template_preview WHERE template_id = ?", mainTemplateId)).isZero();
        assertThat(containerExists("hh-tpl-" + mainTemplateId)).isFalse();
    }

    // ==================================================================
    // 3. 10 concurrent ensures -> exactly one row/container; runtime + HTTP verification
    // ==================================================================

    @Test
    @Order(3)
    void concurrentEnsureStartsExactlyOneSharedPreviewAndServesTemplatePage() throws Exception {
        assumeFixtures();
        long[] appCountsBefore = appDataCounts();
        List<String> appsBefore = appIds(tokenA);

        int clients = 10;
        ExecutorService pool = Executors.newFixedThreadPool(clients);
        CountDownLatch ready = new CountDownLatch(clients);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<HttpResult>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < clients; i++) {
                futures.add(pool.submit((Callable<HttpResult>) () -> {
                    ready.countDown();
                    assertThat(go.await(20, TimeUnit.SECONDS)).isTrue();
                    return get("/app-templates/" + mainTemplateId + "/preview", tokenA);
                }));
            }
            assertThat(ready.await(20, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            List<HttpResult> results = new ArrayList<>();
            for (Future<HttpResult> future : futures) {
                results.add(future.get(90, TimeUnit.SECONDS));
            }
            Set<Integer> portsSeen = new LinkedHashSet<>();
            for (HttpResult result : results) {
                assertThat(result.status()).isEqualTo(200);
                assertThat(result.headers().firstValue("cache-control").orElse(""))
                        .as("ensure response must be no-store").contains("no-store");
                JsonNode body = json(result);
                assertThat(body.path("code").asText()).as("body=%s", truncate(result.body())).isEqualTo("0");
                JsonNode data = body.path("data");
                assertThat(data.path("templateId").asText()).isEqualTo(mainTemplateId);
                assertThat(data.path("status").asText())
                        .as("concurrent ensure body=%s", truncate(result.body()))
                        .isIn(AppConstants.PREVIEW_STATUS_STARTING, AppConstants.PREVIEW_STATUS_RUNNING);
                int clientPort = data.path("port").asInt();
                assertThat(clientPort).isBetween(appProperties.getPreviewPortMin(), appProperties.getPreviewPortMax());
                portsSeen.add(clientPort);
                assertThat(data.path("url").asText()).isEqualTo("http://127.0.0.1:" + clientPort);
                assertThat(data.path("errorCode").isNull() || data.path("errorCode").isMissingNode()).isTrue();
            }
            assertThat(portsSeen).as("all concurrent clients share the same persisted port").hasSize(1);
        } finally {
            pool.shutdownNow();
        }

        // Single-flight: exactly one state row is created for the template, never ten. The
        // container appears asynchronously once the start task reaches Docker, so it is asserted
        // after the preview reaches RUNNING below.
        assertThat(count("SELECT count(*) FROM t_app_template_preview WHERE template_id = ?", mainTemplateId))
                .isEqualTo(1);
        String containerName = "hh-tpl-" + mainTemplateId;

        JsonNode running = waitForRunning(mainTemplateId, tokenA, START_TIMEOUT_MILLIS);
        int previewPort = running.path("port").asInt();
        assertThat(previewPort).isBetween(appProperties.getPreviewPortMin(), appProperties.getPreviewPortMax());
        assertThat(previewPort).as("template preview port must differ from the source app preview port")
                .isNotEqualTo(sourcePreviewPort);
        assertThat(running.path("status").asText()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(running.path("url").asText()).isEqualTo("http://127.0.0.1:" + previewPort);
        assertThat(running.path("lastError").isNull() || running.path("lastError").isMissingNode()).isTrue();

        // Exactly one template preview container exists once the preview is up.
        assertThat(templatePreviewContainerNames(mainTemplateId)).containsExactly(containerName);
        assertThat(containerRunning(containerName)).isTrue();

        // --- persisted row fields ---
        Map<String, Object> row = dbPreviewRow(mainTemplateId);
        assertThat(row.get("provider")).isEqualTo(AppConstants.PREVIEW_PROVIDER_DOCKER);
        assertThat(row.get("container_name")).isEqualTo(containerName);
        assertThat(row.get("status")).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(row.get("host_port")).isEqualTo(previewPort);
        assertThat(row.get("preview_url")).isEqualTo("http://127.0.0.1:" + previewPort);
        assertThat(row.get("tree_hash")).isEqualTo(mainTreeHash);
        assertThat(row.get("error_code")).isNull();
        assertThat(row.get("last_error")).isNull();
        assertThat(row.get("last_active_time")).isNotNull();
        assertThat(row.get("create_time")).isNotNull();
        assertThat(row.get("update_time")).isNotNull();
        String containerId = (String) row.get("container_id");
        assertThat(containerId).matches("[0-9a-f]{12,64}");
        assertThat(dockerInspect("{{.Id}}", containerName)).isEqualTo(containerId);

        // --- preview workspace: restored snapshot + marker + dependency hash ---
        Path output = previewService.previewOutput(mainTemplateId);
        Path previewDir = previewService.previewRoot().resolve(mainTemplateId);
        assertThat(output).isDirectory();
        assertThat(output.resolve("package.json")).isRegularFile();
        assertThat(output.resolve("package-lock.json")).isRegularFile();
        assertThat(output.resolve("server.js")).isRegularFile();
        assertThat(Files.readString(output.resolve("server.js"))).contains(mainMarker);
        assertThat(output.resolve(".tree-hash")).doesNotExist();
        assertThat(Files.readString(previewDir.resolve(".tree-hash"), StandardCharsets.UTF_8).trim())
                .isEqualTo(mainTreeHash);
        assertThat(snapshotSupport.computeTreeStats(output).treeHash())
                .as("restored preview output must match the template tree hash").isEqualTo(mainTreeHash);
        assertThat(listDirNames(previewDir)).noneMatch(name -> name.startsWith("output.staging-")
                || name.startsWith("output.old-") || name.startsWith(".tree-hash.tmp-"));
        assertNoInstalledModulesOnHost(output);
        String expectedDepHash = appPreviewService.dependencyHash(output);
        assertThat(expectedDepHash).matches("[0-9a-f]{64}");
        assertThat(row.get("dependency_hash")).isEqualTo(expectedDepHash);

        // --- real Docker container: labels, mounts, port binding, resource limits, isolation ---
        String labels = dockerInspect("{{json .Config.Labels}}", containerName);
        assertThat(labels).contains("\"hh.app.managed\":\"true\"")
                .contains("\"hh.app.id\":\"" + mainTemplateId + "\"")
                .contains("\"hh.app.user\":\"" + userAId + "\"")
                .contains("\"hh.app.kind\":\"template-preview\""); // template kind, not app
        assertThat(dockerInspect("{{.Name}}", containerName)).isEqualTo("/" + containerName);
        assertThat(dockerInspect("{{.State.Running}}", containerName)).isEqualTo("true");
        assertThat(dockerInspect("{{.Config.Image}}", containerName)).isEqualTo(RUNTIME_IMAGE);

        JsonNode mounts = JSON.readTree(dockerInspect("{{json .Mounts}}", containerName));
        assertThat(mounts.isArray()).isTrue();
        assertThat(mounts.size()).as("template preview mounts only output + node_modules volume").isEqualTo(2);
        List<String> destinations = new ArrayList<>();
        List<String> sources = new ArrayList<>();
        String volumeMountName = null;
        for (JsonNode mount : mounts) {
            destinations.add(mount.path("Destination").asText());
            sources.add(mount.path("Source").asText());
            if ("volume".equals(mount.path("Type").asText())) {
                volumeMountName = mount.path("Name").asText();
            }
        }
        assertThat(destinations).containsExactlyInAnyOrder("/app", "/app/node_modules");
        assertThat(volumeMountName).isEqualTo("hh-tpl-" + mainTemplateId + "-modules");
        assertThat(sources).noneMatch(source -> source.contains("docker.sock"))
                .noneMatch(source -> source.replace('\\', '/').contains("_templates"))
                .noneMatch(source -> source.replace('\\', '/').contains("_app_templates"));
        assertThat(sources).anyMatch(source -> source.replace('\\', '/')
                .endsWith("_template_previews/" + mainTemplateId + "/output"));

        JsonNode bindings = JSON.readTree(dockerInspect("{{json .HostConfig.PortBindings}}", containerName));
        JsonNode portBinding = bindings.path("5173/tcp");
        assertThat(portBinding.isArray()).isTrue();
        assertThat(portBinding.size()).isEqualTo(1);
        assertThat(portBinding.get(0).path("HostIp").asText()).isEqualTo("127.0.0.1");
        assertThat(portBinding.get(0).path("HostPort").asText()).isEqualTo(String.valueOf(previewPort));

        long expectedMemory = (long) appProperties.getMemoryMb() * 1024L * 1024L;
        long expectedNanoCpus = Math.round(appProperties.getCpuCount() * 1_000_000_000d);
        String limits = dockerInspect("{{.HostConfig.Memory}}|{{.HostConfig.NanoCpus}}|{{.HostConfig.PidsLimit}}",
                containerName);
        assertThat(limits).isEqualTo(expectedMemory + "|" + expectedNanoCpus + "|" + appProperties.getPidsLimit());
        assertThat(dockerInspect("{{json .HostConfig.CapAdd}}", containerName)).contains("NET_ADMIN");

        // --- page is served without any token and carries the template content marker ---
        String previewUrl = running.path("url").asText();
        assertThat(previewUrl).doesNotContain("satoken").doesNotContain(tokenA).doesNotContain("?");
        HttpResult page = getAbsolute(previewUrl + "/");
        assertThat(page.status()).as("preview page body=%s", truncate(page.body())).isEqualTo(200);
        assertThat(page.body()).contains(mainMarker).contains("id=\"root\"");
        HttpResult pageWithPath = getAbsolute(previewUrl + "/any/client/route");
        assertThat(pageWithPath.status()).isEqualTo(200);
        assertThat(pageWithPath.body()).contains(mainMarker);

        // --- refresh=false renews last_active_time of a healthy RUNNING preview ---
        Date oldActive = new Date(System.currentTimeMillis() - 3_600_000L);
        updateLastActive(mainTemplateId, oldActive);
        HttpResult renew = get("/app-templates/" + mainTemplateId + "/preview?refresh=false", tokenA);
        assertThat(renew.headers().firstValue("cache-control").orElse("")).contains("no-store");
        JsonNode renewBody = json(renew);
        assertThat(renewBody.path("code").asText()).isEqualTo("0");
        JsonNode renewData = renewBody.path("data");
        assertThat(renewData.path("status").asText()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(renewData.path("port").asInt()).isEqualTo(previewPort);
        assertThat(renewData.path("url").asText()).isEqualTo("http://127.0.0.1:" + previewPort);
        Map<String, Object> renewed = dbPreviewRow(mainTemplateId);
        assertThat(timeMillis(renewed, "last_active_time"))
                .as("refresh=false must renew last_active_time")
                .isGreaterThan(oldActive.getTime() + 1_000L);
        assertThat(count("SELECT count(*) FROM t_app_template_preview WHERE template_id = ?", mainTemplateId))
                .isEqualTo(1);
        // One more refresh must not start a second container or move the shared port.
        JsonNode refreshedAgain = viewTemplatePreview(mainTemplateId, tokenA);
        assertThat(refreshedAgain.path("status").asText()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(refreshedAgain.path("port").asInt()).isEqualTo(previewPort);
        assertThat(templatePreviewContainerNames(mainTemplateId)).containsExactly(containerName);
        assertThat(count("SELECT count(*) FROM t_app_template_preview WHERE template_id = ?", mainTemplateId))
                .isEqualTo(1);

        // --- experiencing a template never writes application data ---
        assertThat(appDataCounts()).as("application data tables must be untouched by template experience")
                .containsExactly(appCountsBefore);
        assertThat(appIds(tokenA)).as("GET /apps must not change when experiencing a template")
                .containsExactlyElementsOf(appsBefore);
        assertThat(count("SELECT count(*) FROM t_app_template WHERE id = ?", mainTemplateId)).isEqualTo(1);
        assertThat(Files.exists(mainSnapshotFile)).isTrue();
        assertThat(Files.exists(mainThumbnailFile)).isTrue();
    }

    // ==================================================================
    // 4. refresh=false is read-only; transient ERROR never pollutes the persisted row
    // ==================================================================

    @Test
    @Order(4)
    void refreshFalseIsReadOnlyAndTransientErrorsNeverTouchThePersistedRow() throws Exception {
        assumeFixtures();
        String containerName = "hh-tpl-" + mainTemplateId;
        ensureRunning(mainTemplateId);
        Map<String, Object> baseline = dbPreviewRow(mainTemplateId);
        assertThat(baseline.get("status")).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        int previewPort = number(baseline, "host_port");

        // (a) Healthy RUNNING + refresh=false: renews last_active_time, never writes ERROR/STOPPED.
        Date oldActive = new Date(System.currentTimeMillis() - 3_600_000L);
        updateLastActive(mainTemplateId, oldActive);
        JsonNode renewed = viewTemplatePreview(mainTemplateId, tokenA);
        assertThat(renewed.path("status").asText()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(renewed.path("port").asInt()).isEqualTo(previewPort);
        assertThat(renewed.path("url").asText()).isEqualTo("http://127.0.0.1:" + previewPort);
        assertThat(timeMillis(dbPreviewRow(mainTemplateId), "last_active_time"))
                .isGreaterThan(oldActive.getTime() + 1_000L);

        // (b) Container stopped externally: refresh=false returns a TRANSIENT ERROR/B020001 and
        //     leaves the persisted RUNNING row (and its error/timestamps) completely untouched.
        docker("stop", containerName);
        assertThat(containerRunning(containerName)).isFalse();
        Map<String, Object> beforeTransient = dbPreviewRow(mainTemplateId);
        HttpResult transientResult = get("/app-templates/" + mainTemplateId + "/preview?refresh=false", tokenA);
        assertThat(transientResult.status()).isEqualTo(200);
        assertThat(transientResult.headers().firstValue("cache-control").orElse("")).contains("no-store");
        JsonNode transientBody = json(transientResult);
        assertThat(transientBody.path("code").asText()).isEqualTo("0");
        JsonNode transientData = transientBody.path("data");
        assertThat(transientData.path("status").asText()).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(transientData.path("errorCode").asText()).isEqualTo(AppErrorCode.APP_RUNTIME_UNAVAILABLE.code());
        assertThat(transientData.path("lastError").asText()).isEqualTo(TRANSIENT_HEALTH_MESSAGE);
        assertThat(transientData.path("port").asInt()).isEqualTo(previewPort);
        assertThat(transientData.path("url").asText()).isEqualTo("http://127.0.0.1:" + previewPort);
        Map<String, Object> afterTransient = dbPreviewRow(mainTemplateId);
        assertThat(afterTransient.get("status")).as("transient ERROR must not be persisted").isEqualTo("RUNNING");
        assertThat(afterTransient.get("error_code")).isNull();
        assertThat(afterTransient.get("last_error")).isNull();
        assertThat(afterTransient.get("update_time")).isEqualTo(beforeTransient.get("update_time"));
        assertThat(afterTransient.get("last_active_time")).isEqualTo(beforeTransient.get("last_active_time"));

        // (c) ensure (refresh=true) recovers the unhealthy RUNNING preview via the existing stopped
        //     container, keeping the same port; the row ends RUNNING again.
        JsonNode ensureResult = ensureTemplatePreview(mainTemplateId, tokenA);
        assertThat(ensureResult.path("status").asText())
                .isIn(AppConstants.PREVIEW_STATUS_STARTING, AppConstants.PREVIEW_STATUS_RUNNING);
        JsonNode recovered = waitForRunning(mainTemplateId, tokenA, TERMINAL_TIMEOUT_MILLIS);
        assertThat(recovered.path("port").asInt()).isEqualTo(previewPort);
        assertThat(containerRunning(containerName)).isTrue();
        Map<String, Object> afterRecover = dbPreviewRow(mainTemplateId);
        assertThat(afterRecover.get("status")).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(afterRecover.get("error_code")).isNull();
        assertThat(afterRecover.get("last_error")).isNull();
        assertThat(getAbsolute("http://127.0.0.1:" + previewPort + "/").body()).contains(mainMarker);

        // (d) refresh=false on a never-visited template: synthetic STOPPED, no row/port/container.
        HttpResult stoppedResult = get("/app-templates/" + seedTemplateId + "/preview?refresh=false", tokenA);
        assertThat(stoppedResult.status()).isEqualTo(200);
        assertThat(stoppedResult.headers().firstValue("cache-control").orElse("")).contains("no-store");
        JsonNode stoppedBody = json(stoppedResult);
        assertThat(stoppedBody.path("code").asText()).isEqualTo("0");
        JsonNode stoppedData = stoppedBody.path("data");
        assertThat(stoppedData.path("templateId").asText()).isEqualTo(seedTemplateId);
        assertThat(stoppedData.path("status").asText()).isEqualTo(AppConstants.PREVIEW_STATUS_STOPPED);
        assertThat(stoppedData.path("url").isNull() || stoppedData.path("url").isMissingNode()).isTrue();
        assertThat(stoppedData.path("port").isNull() || stoppedData.path("port").isMissingNode()).isTrue();
        assertThat(stoppedData.path("errorCode").isNull() || stoppedData.path("errorCode").isMissingNode()).isTrue();
        assertThat(count("SELECT count(*) FROM t_app_template_preview WHERE template_id = ?", seedTemplateId)).isZero();
        assertThat(containerExists("hh-tpl-" + seedTemplateId)).isFalse();
        assertThat(previewService.previewOutput(seedTemplateId)).doesNotExist();
    }

    // ==================================================================
    // 5. deleting the source app keeps template snapshot/thumbnail/preview row/container
    // ==================================================================

    @Test
    @Order(5)
    void deletingSourceAppKeepsTemplateSnapshotThumbnailPreviewRowAndContainer() throws Exception {
        assumeFixtures();
        ensureRunning(mainTemplateId);
        Map<String, Object> before = dbPreviewRow(mainTemplateId);
        int previewPort = number(before, "host_port");
        String containerName = "hh-tpl-" + mainTemplateId;
        assertThat(containerRunning(containerName)).isTrue();

        // Sanity: the source app and its own preview container/row exist before deletion.
        assertThat(count("SELECT count(*) FROM t_chat_room WHERE id = ? AND deleted = 0", sourceAppId)).isEqualTo(1);
        assertThat(containerRunning("hh-app-" + sourceAppId)).isTrue();
        assertThat(count("SELECT count(*) FROM t_app_preview WHERE room_id = ?", sourceAppId)).isEqualTo(1);

        HttpResult deleted = delete("/apps/" + sourceAppId, tokenA);
        assertThat(deleted.status()).isEqualTo(200);
        assertThat(json(deleted).path("code").asText()).as("delete app body=%s", truncate(deleted.body())).isEqualTo("0");

        // Only the application side is removed.
        assertThat(count("SELECT count(*) FROM t_chat_room WHERE id = ? AND deleted = 0", sourceAppId)).isZero();
        assertThat(count("SELECT count(*) FROM t_chat_room WHERE id = ? AND deleted = 1", sourceAppId))
                .as("app rooms are logically deleted").isEqualTo(1);
        assertThat(count("SELECT count(*) FROM t_app_preview WHERE room_id = ?", sourceAppId)).isZero();
        assertThat(count("SELECT count(*) FROM t_app_version WHERE room_id = ?", sourceAppId)).isZero();
        assertThat(count("SELECT count(*) FROM t_app_run WHERE room_id = ?", sourceAppId)).isZero();
        assertThat(containerExists("hh-app-" + sourceAppId)).isFalse();
        assertThat(workspaceProperties.roomPath(userAId, sourceAppId)).doesNotExist();
        assertThat(appProperties.snapshotRoot(workspaceProperties.basePath()).resolve(userAId).resolve(sourceAppId))
                .doesNotExist();

        // Template row, snapshot, thumbnail and the shared preview survive untouched.
        assertThat(count("SELECT count(*) FROM t_app_template WHERE id = ?", mainTemplateId)).isEqualTo(1);
        assertThat(mainSnapshotFile).isRegularFile();
        assertThat(Files.size(mainSnapshotFile)).isPositive();
        assertThat(mainThumbnailFile).isRegularFile();
        assertThat(Files.size(mainThumbnailFile)).isPositive();
        JsonNode detail = json(get("/app-templates/" + mainTemplateId, tokenA));
        assertThat(detail.path("code").asText()).isEqualTo("0");
        assertThat(detail.path("data").path("hasThumbnail").asBoolean()).isTrue();
        HttpResult thumbnail = get("/app-templates/" + mainTemplateId + "/thumbnail", tokenA);
        assertThat(thumbnail.status()).isEqualTo(200);
        assertThat(thumbnail.headers().firstValue("content-type").orElse("")).contains("image/png");

        Map<String, Object> row = dbPreviewRow(mainTemplateId);
        assertThat(row.get("status")).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(number(row, "host_port")).isEqualTo(previewPort);
        assertThat(containerRunning(containerName)).isTrue();
        assertThat(templatePreviewContainerNames(mainTemplateId)).containsExactly(containerName);
        assertThat(getAbsolute("http://127.0.0.1:" + previewPort + "/").body()).contains(mainMarker).contains("id=\"root\"");
        JsonNode view = viewTemplatePreview(mainTemplateId, tokenA);
        assertThat(view.path("status").asText()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(view.path("port").asInt()).isEqualTo(previewPort);
        assertThat(count("SELECT count(*) FROM t_chat_room WHERE id = ? AND deleted = 0", sourceAppId)).isZero();
    }

    // ==================================================================
    // 6. startup reconciliation: healthy keep/backfill, stopped -> STOPPED, orphan cleanup,
    //    template-gone cleanup, stale artifact cleanup, app containers untouched
    // ==================================================================

    @Test
    @Order(6)
    void startupReconcileAlignsRowsCleansOrphansAndPreservesAppContainers() throws Exception {
        assumeFixtures();
        String mainContainer = "hh-tpl-" + mainTemplateId;
        ensureRunning(mainTemplateId);
        int previewPort = number(dbPreviewRow(mainTemplateId), "host_port");

        // --- (a) healthy running container: stays RUNNING, refreshes activity, backfills hashes ---
        Date oldActive = new Date(System.currentTimeMillis() - 2 * 3_600_000L);
        jdbc.update("UPDATE t_app_template_preview SET tree_hash = NULL, dependency_hash = NULL, last_active_time = ? "
                + "WHERE template_id = ?", oldActive, mainTemplateId);
        previewService.reconcileOnStartup();
        Map<String, Object> reconciledHealthy = dbPreviewRow(mainTemplateId);
        assertThat(reconciledHealthy.get("status")).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(reconciledHealthy.get("tree_hash")).as("reconcile backfills tree_hash from the template")
                .isEqualTo(mainTreeHash);
        assertThat((String) reconciledHealthy.get("dependency_hash")).matches("[0-9a-f]{64}");
        assertThat(reconciledHealthy.get("container_id")).isNotNull();
        assertThat(reconciledHealthy.get("container_name")).isEqualTo(mainContainer);
        assertThat(timeMillis(reconciledHealthy, "last_active_time")).isGreaterThan(oldActive.getTime() + 1_000L);
        assertThat(reconciledHealthy.get("last_error")).isNull();
        assertThat(reconciledHealthy.get("error_code")).isNull();
        assertThat(containerRunning(mainContainer)).isTrue();

        // --- (b) externally stopped container: reconcile marks STOPPED (keeps container id/port) ---
        docker("stop", mainContainer);
        previewService.reconcileOnStartup();
        Map<String, Object> reconciledStopped = dbPreviewRow(mainTemplateId);
        assertThat(reconciledStopped.get("status")).isEqualTo(AppConstants.PREVIEW_STATUS_STOPPED);
        assertThat(reconciledStopped.get("error_code")).isNull();
        assertThat(reconciledStopped.get("last_error")).isNull();
        assertThat(number(reconciledStopped, "host_port")).isEqualTo(previewPort);
        assertThat(reconciledStopped.get("container_id")).isNotNull();
        assertThat(containerExists(mainContainer)).isTrue();
        assertThat(containerRunning(mainContainer)).isFalse();
        // Next ensure resumes on the SAME port from the existing stopped container.
        ensureRunning(mainTemplateId);
        assertThat(number(dbPreviewRow(mainTemplateId), "host_port")).isEqualTo(previewPort);
        assertThat(containerRunning(mainContainer)).isTrue();
        assertThat(getAbsolute("http://127.0.0.1:" + previewPort + "/").body()).contains(mainMarker);

        // --- (c) leftover resources: orphan container, template-gone row, orphan dir, stale artifacts ---
        String orphanTplContainer = "hh-tpl-itbt-orphan-" + suffix;
        docker("create", "--name", orphanTplContainer,
                "--label", "hh.app.managed=true",
                "--label", "hh.app.kind=template-preview",
                "--label", "hh.app.id=itbt-orphan-" + suffix,
                "--label", "hh.app.user=" + userAId,
                RUNTIME_IMAGE);
        orphanContainerNames.add(orphanTplContainer);

        // Preview row whose template row is gone (simulates a residual row after template deletion).
        DirectTemplate gone = createDirectTemplate(userAId, "ITBT 孤儿模板", "gone", "ITBT_GONE_" + suffix);
        String goneId = gone.templateId();
        String goneContainer = "hh-tpl-" + goneId;
        Date now = new Date();
        previewMapper.insert(AppTemplatePreviewDO.builder()
                .templateId(goneId)
                .provider(AppConstants.PREVIEW_PROVIDER_DOCKER)
                .containerName(goneContainer)
                .status(AppConstants.PREVIEW_STATUS_STOPPED)
                .createTime(now)
                .updateTime(now)
                .build());
        docker("create", "--name", goneContainer,
                "--label", "hh.app.managed=true",
                "--label", "hh.app.kind=template-preview",
                "--label", "hh.app.id=" + goneId,
                "--label", "hh.app.user=" + userAId,
                RUNTIME_IMAGE);
        orphanContainerNames.add(goneContainer);
        docker("volume", "create", "hh-tpl-" + goneId + "-modules");
        Path goneDir = previewService.previewRoot().resolve(goneId);
        Files.createDirectories(goneDir.resolve("output"));
        Files.writeString(goneDir.resolve("output").resolve("stale.txt"), "stale");
        jdbc.update("DELETE FROM t_app_template WHERE id = ?", goneId);

        // Orphan workspace directory (no template, no state row).
        Path orphanDir = previewService.previewRoot().resolve("itbt-orphan-dir-" + suffix);
        Files.createDirectories(orphanDir.resolve("output"));
        Files.writeString(orphanDir.resolve("output").resolve("leftover.txt"), "leftover");
        orphanPreviewDirs.add(orphanDir);

        // Stale swap/marker artifacts inside the KNOWN main preview directory.
        Path mainPreviewDir = previewService.previewRoot().resolve(mainTemplateId);
        Path staleStaging = Files.createDirectories(mainPreviewDir.resolve("output.staging-itbt-" + suffix));
        Files.writeString(staleStaging.resolve("half.txt"), "half");
        Path staleOld = Files.createDirectories(mainPreviewDir.resolve("output.old-itbt-" + suffix));
        Files.writeString(staleOld.resolve("old.txt"), "old");
        Files.writeString(mainPreviewDir.resolve(".tree-hash.tmp-itbt-" + suffix), "tmp");

        // A real application container that reconciliation must never touch.
        JsonNode probeApp = createApp(tokenA, "ITBT 探针应用", seedTemplateId);
        String probeAppId = probeApp.path("appId").asText();
        assertThat(containerRunning("hh-app-" + probeAppId)).isTrue();
        String probeContainer = "hh-app-" + probeAppId;

        previewService.reconcileOnStartup();

        // Orphan kind=template-preview container removed.
        assertThat(containerExists(orphanTplContainer)).isFalse();
        // Template-gone preview row: container, volume, preview dir and row are all removed.
        assertThat(containerExists(goneContainer)).isFalse();
        assertThat(volumeExists("hh-tpl-" + goneId + "-modules")).isFalse();
        assertThat(goneDir).doesNotExist();
        assertThat(dbPreviewRow(goneId)).isNull();
        assertThat(mainSnapshotFile).as("reconcile never touches template snapshots").isRegularFile();
        assertThat(mainThumbnailFile).as("reconcile never touches template thumbnails").isRegularFile();
        // Orphan workspace directory removed; stale artifacts in the known dir removed; output kept.
        assertThat(orphanDir).doesNotExist();
        assertThat(staleStaging).doesNotExist();
        assertThat(staleOld).doesNotExist();
        assertThat(mainPreviewDir.resolve(".tree-hash.tmp-itbt-" + suffix)).doesNotExist();
        assertThat(previewService.previewOutput(mainTemplateId)).isDirectory();
        assertThat(Files.readString(mainPreviewDir.resolve(".tree-hash"), StandardCharsets.UTF_8).trim())
                .isEqualTo(mainTreeHash);
        // The real application container and its preview row are untouched.
        assertThat(containerRunning(probeContainer)).isTrue();
        assertThat(count("SELECT count(*) FROM t_app_preview WHERE room_id = ? AND status = 'RUNNING'", probeAppId))
                .isEqualTo(1);
        // Main shared preview survives RUNNING and still serves the marker page.
        Map<String, Object> afterOrphans = dbPreviewRow(mainTemplateId);
        assertThat(afterOrphans.get("status")).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(number(afterOrphans, "host_port")).isEqualTo(previewPort);
        assertThat(containerRunning(mainContainer)).isTrue();
        assertThat(getAbsolute("http://127.0.0.1:" + previewPort + "/").body()).contains(mainMarker);
        // Clean up the probe app through the real delete flow.
        HttpResult probeDeleted = delete("/apps/" + probeAppId, tokenA);
        assertThat(json(probeDeleted).path("code").asText()).isEqualTo("0");
        assertThat(containerExists(probeContainer)).isFalse();

        // --- (d) container removed externally: reconcile -> STOPPED/container_id null; ensure recreates ---
        docker("rm", "-f", mainContainer);
        previewService.reconcileOnStartup();
        Map<String, Object> reconciledMissing = dbPreviewRow(mainTemplateId);
        assertThat(reconciledMissing.get("status")).isEqualTo(AppConstants.PREVIEW_STATUS_STOPPED);
        assertThat(reconciledMissing.get("container_id")).isNull();
        assertThat(reconciledMissing.get("error_code")).isNull();
        assertThat(number(reconciledMissing, "host_port")).isEqualTo(previewPort);
        ensureRunning(mainTemplateId);
        assertThat(number(dbPreviewRow(mainTemplateId), "host_port")).isEqualTo(previewPort);
        assertThat(containerRunning(mainContainer)).isTrue();
        assertThat(getAbsolute("http://127.0.0.1:" + previewPort + "/").body()).contains(mainMarker);
    }

    // ==================================================================
    // 7. idle cleanup: expired RUNNING -> STOPPED (container stopped, port/workspace/volume kept)
    //    and "continue experience" resumes on the same port; fresh previews are untouched
    // ==================================================================

    @Test
    @Order(7)
    void idleCleanupStopsExpiredPreviewAndResumesOnSamePort() throws Exception {
        assumeFixtures();
        String containerName = "hh-tpl-" + mainTemplateId;
        stopAllOurPreviews();
        ensureRunning(mainTemplateId);
        Map<String, Object> runningRow = dbPreviewRow(mainTemplateId);
        int previewPort = number(runningRow, "host_port");
        assertThat(runningRow.get("status")).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(containerRunning(containerName)).isTrue();

        // Fresh activity: cleanup leaves the RUNNING preview alone.
        updateLastActive(mainTemplateId, new Date());
        previewService.cleanupIdleTemplatePreviews();
        assertThat(dbPreviewRow(mainTemplateId).get("status")).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(containerRunning(containerName)).isTrue();

        // Expired activity: container stopped, row STOPPED, port/workspace/volume retained.
        Date expired = new Date(System.currentTimeMillis() - 2 * 3_600_000L);
        updateLastActive(mainTemplateId, expired);
        previewService.cleanupIdleTemplatePreviews();
        Map<String, Object> stoppedRow = dbPreviewRow(mainTemplateId);
        assertThat(stoppedRow.get("status")).isEqualTo(AppConstants.PREVIEW_STATUS_STOPPED);
        assertThat(stoppedRow.get("error_code")).isNull();
        assertThat(stoppedRow.get("last_error")).isNull();
        assertThat(number(stoppedRow, "host_port")).as("idle stop keeps the persisted port").isEqualTo(previewPort);
        assertThat(stoppedRow.get("container_name")).isEqualTo(containerName);
        assertThat(containerExists(containerName)).isTrue();
        assertThat(containerRunning(containerName)).isFalse();
        assertThat(previewService.previewOutput(mainTemplateId)).isDirectory();
        assertThat(Files.readString(previewService.previewRoot().resolve(mainTemplateId).resolve(".tree-hash"),
                StandardCharsets.UTF_8).trim()).isEqualTo(mainTreeHash);
        assertThat(volumeExists("hh-tpl-" + mainTemplateId + "-modules")).isTrue();
        assertThat(count("SELECT count(*) FROM t_app_template_preview WHERE template_id = ?", mainTemplateId))
                .isEqualTo(1);

        // refresh=false reports the paused state as-is: no restart, no state change.
        JsonNode viewed = viewTemplatePreview(mainTemplateId, tokenA);
        assertThat(viewed.path("status").asText()).isEqualTo(AppConstants.PREVIEW_STATUS_STOPPED);
        assertThat(viewed.path("port").asInt()).isEqualTo(previewPort);
        assertThat(viewed.path("url").asText()).isEqualTo("http://127.0.0.1:" + previewPort);
        assertThat(viewed.path("errorCode").isNull() || viewed.path("errorCode").isMissingNode()).isTrue();
        assertThat(dbPreviewRow(mainTemplateId).get("status")).isEqualTo(AppConstants.PREVIEW_STATUS_STOPPED);
        assertThat(containerRunning(containerName)).isFalse();

        // "Continue experience" resumes on the SAME port, reusing the workspace and dependency volume.
        ensureRunning(mainTemplateId);
        Map<String, Object> resumed = dbPreviewRow(mainTemplateId);
        assertThat(resumed.get("status")).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(number(resumed, "host_port")).isEqualTo(previewPort);
        assertThat(resumed.get("error_code")).isNull();
        assertThat(containerRunning(containerName)).isTrue();
        assertThat(getAbsolute("http://127.0.0.1:" + previewPort + "/").body())
                .contains(mainMarker).contains("id=\"root\"");
        assertThat(viewTemplatePreview(mainTemplateId, tokenA).path("status").asText())
                .isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
    }

    // ==================================================================
    // 8. LRU: max=2 + 3 templates -> the least recently active RUNNING preview is stopped
    // ==================================================================

    @Test
    @Order(8)
    void lruEvictsLeastRecentlyActivePreviewWhenCapacityExceeded() throws Exception {
        assumeFixtures();
        DirectTemplate tA = createDirectTemplate(userAId, "ITBT LRU A", "lrua", "ITBT_LRU_A_" + suffix);
        DirectTemplate tB = createDirectTemplate(userAId, "ITBT LRU B", "lrub", "ITBT_LRU_B_" + suffix);
        DirectTemplate tC = createDirectTemplate(userAId, "ITBT LRU C", "lruc", "ITBT_LRU_C_" + suffix);
        stopAllOurPreviews();
        int previousMax = appProperties.getTemplatePreviewMaxCount();
        appProperties.setTemplatePreviewMaxCount(2);
        try {
            // A then B fill the capacity (2 active previews).
            ensureRunning(tA.templateId());
            ensureRunning(tB.templateId());
            Map<String, Object> rowA = dbPreviewRow(tA.templateId());
            Map<String, Object> rowB = dbPreviewRow(tB.templateId());
            assertThat(rowA.get("status")).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
            assertThat(rowB.get("status")).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
            int portA = number(rowA, "host_port");
            int portB = number(rowB, "host_port");
            assertThat(portA).isNotEqualTo(portB);
            assertThat(portA).isNotEqualTo(number(dbPreviewRow(mainTemplateId), "host_port"));

            // A becomes the least recently active RUNNING preview; B stays more recent.
            Date now = new Date();
            updateLastActive(tA.templateId(), new Date(now.getTime() - 2 * 3_600_000L));
            updateLastActive(tB.templateId(), new Date(now.getTime() - 60_000L));

            // C starts -> capacity enforcement evicts A (oldest RUNNING) and keeps the limit at 2.
            ensureRunning(tC.templateId());
            Map<String, Object> afterC_A = dbPreviewRow(tA.templateId());
            Map<String, Object> afterC_B = dbPreviewRow(tB.templateId());
            Map<String, Object> afterC_C = dbPreviewRow(tC.templateId());
            assertThat(afterC_A.get("status")).as("LRU victim A must be STOPPED").isEqualTo(AppConstants.PREVIEW_STATUS_STOPPED);
            assertThat(afterC_A.get("error_code")).isNull();
            assertThat(afterC_A.get("last_error")).isNull();
            assertThat(number(afterC_A, "host_port")).as("evicted preview keeps its port").isEqualTo(portA);
            assertThat(afterC_B.get("status")).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
            assertThat(afterC_C.get("status")).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
            assertThat(containerExists("hh-tpl-" + tA.templateId())).isTrue();
            assertThat(containerRunning("hh-tpl-" + tA.templateId())).isFalse();
            assertThat(containerRunning("hh-tpl-" + tB.templateId())).isTrue();
            assertThat(containerRunning("hh-tpl-" + tC.templateId())).isTrue();
            assertThat(previewService.previewOutput(tA.templateId())).isDirectory();
            assertThat(volumeExists("hh-tpl-" + tA.templateId() + "-modules")).isTrue();
            assertThat(count("SELECT count(*) FROM t_app_template_preview WHERE template_id IN (?, ?, ?)",
                    tA.templateId(), tB.templateId(), tC.templateId())).isEqualTo(3);
            assertThat(count("SELECT count(*) FROM t_app_template_preview WHERE template_id IN (?, ?, ?) "
                    + "AND status = 'RUNNING'", tA.templateId(), tB.templateId(), tC.templateId())).isEqualTo(2);

            // The evicted experience page observes STOPPED and "continue experience" evicts B (now oldest).
            JsonNode viewA = viewTemplatePreview(tA.templateId(), tokenA);
            assertThat(viewA.path("status").asText()).isEqualTo(AppConstants.PREVIEW_STATUS_STOPPED);
            assertThat(viewA.path("port").asInt()).isEqualTo(portA);
            assertThat(viewA.path("errorCode").isNull() || viewA.path("errorCode").isMissingNode()).isTrue();
            ensureRunning(tA.templateId());
            Map<String, Object> afterRetry_A = dbPreviewRow(tA.templateId());
            Map<String, Object> afterRetry_B = dbPreviewRow(tB.templateId());
            Map<String, Object> afterRetry_C = dbPreviewRow(tC.templateId());
            assertThat(afterRetry_A.get("status")).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
            assertThat(number(afterRetry_A, "host_port")).as("resumed preview reuses its stable port")
                    .isEqualTo(portA);
            assertThat(afterRetry_B.get("status")).as("next-oldest preview B is evicted")
                    .isEqualTo(AppConstants.PREVIEW_STATUS_STOPPED);
            assertThat(afterRetry_C.get("status")).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
            assertThat(containerRunning("hh-tpl-" + tA.templateId())).isTrue();
            assertThat(containerRunning("hh-tpl-" + tB.templateId())).isFalse();
            assertThat(containerRunning("hh-tpl-" + tC.templateId())).isTrue();
            assertThat(getAbsolute("http://127.0.0.1:" + portA + "/").body()).contains(tA.marker());
        } finally {
            appProperties.setTemplatePreviewMaxCount(previousMax);
        }
    }

    // ==================================================================
    // 9. corrupt/missing snapshots: A020012 without a running container, retry after repair,
    //    reconcile with a missing snapshot
    // ==================================================================

    @Test
    @Order(9)
    void corruptAndMissingSnapshotsBecomeUnavailableAndRecover() throws Exception {
        assumeFixtures();
        ensureRunning(mainTemplateId);
        String mainContainer = "hh-tpl-" + mainTemplateId;
        int previewPort = number(dbPreviewRow(mainTemplateId), "host_port");
        byte[] mainSnapshotBytes = Files.readAllBytes(mainSnapshotFile);

        // ---- (a) first start with a CORRUPT snapshot -> ERROR/A020012, no container; retry after fix ----
        DirectTemplate corrupt = createDirectTemplate(userAId, "ITBT 损坏模板", "corrupt", "ITBT_CORRUPT_" + suffix);
        byte[] corruptSnapshotBytes = Files.readAllBytes(corrupt.snapshotFile());
        Files.writeString(corrupt.snapshotFile(), "this is not a gzip snapshot archive", StandardCharsets.UTF_8);
        JsonNode corruptEnsure = ensureTemplatePreview(corrupt.templateId(), tokenA);
        assertThat(corruptEnsure.path("status").asText())
                .isIn(AppConstants.PREVIEW_STATUS_STARTING, AppConstants.PREVIEW_STATUS_ERROR);
        JsonNode corruptError = waitForTerminal(corrupt.templateId(), TERMINAL_TIMEOUT_MILLIS);
        assertThat(corruptError.path("status").asText()).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(corruptError.path("errorCode").asText()).isEqualTo(AppErrorCode.APP_TEMPLATE_UNAVAILABLE.code());
        assertThat(corruptError.path("lastError").asText()).isEqualTo(A020012_MESSAGE);
        int corruptPort = corruptError.path("port").asInt();
        assertThat(corruptPort).isBetween(appProperties.getPreviewPortMin(), appProperties.getPreviewPortMax());
        assertThat(corruptError.path("url").asText()).isEqualTo("http://127.0.0.1:" + corruptPort);
        Map<String, Object> corruptRow = dbPreviewRow(corrupt.templateId());
        assertThat(corruptRow.get("status")).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(corruptRow.get("error_code")).isEqualTo(AppErrorCode.APP_TEMPLATE_UNAVAILABLE.code());
        assertThat(corruptRow.get("last_error")).isEqualTo(A020012_MESSAGE);
        assertThat(corruptRow.get("container_id")).isNull();
        assertThat(corruptRow.get("tree_hash")).isNull();
        assertThat((String) corruptRow.get("last_error")).doesNotContain("C:\\").doesNotContain("D:\\")
                .doesNotContain("_template_previews").doesNotContain(userAId);
        assertThat(containerExists("hh-tpl-" + corrupt.templateId())).isFalse();
        assertThat(templatePreviewContainerNames(corrupt.templateId())).isEmpty();
        assertThat(previewService.previewOutput(corrupt.templateId())).doesNotExist();
        assertThat(listDirNames(previewService.previewRoot().resolve(corrupt.templateId())))
                .noneMatch(name -> name.startsWith("output.staging-"));
        // refresh=false returns the persisted ERROR/A020012 as-is.
        JsonNode corruptView = viewTemplatePreview(corrupt.templateId(), tokenA);
        assertThat(corruptView.path("status").asText()).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(corruptView.path("errorCode").asText()).isEqualTo(AppErrorCode.APP_TEMPLATE_UNAVAILABLE.code());
        assertThat(corruptView.path("lastError").asText()).isEqualTo(A020012_MESSAGE);

        // ERROR -> reconcile -> STOPPED: the row converges to a clean STOPPED (error columns cleared
        // in the database, port retained) because no container exists for the failed preview.
        previewService.reconcileOnStartup();
        Map<String, Object> corruptReconciled = dbPreviewRow(corrupt.templateId());
        assertThat(corruptReconciled.get("status")).as("ERROR row with no container converges to STOPPED")
                .isEqualTo(AppConstants.PREVIEW_STATUS_STOPPED);
        assertThat(corruptReconciled.get("error_code")).as("ERROR->STOPPED clears error_code").isNull();
        assertThat(corruptReconciled.get("last_error")).as("ERROR->STOPPED clears last_error").isNull();
        assertThat(corruptReconciled.get("container_id")).isNull();
        assertThat(number(corruptReconciled, "host_port")).isEqualTo(corruptPort);

        // Restore the valid snapshot -> retry succeeds on the same persisted port.
        Files.write(corrupt.snapshotFile(), corruptSnapshotBytes);
        // STOPPED -> ensure claim: the STARTING claim clears error columns synchronously (persisted).
        JsonNode corruptClaim = ensureTemplatePreview(corrupt.templateId(), tokenA);
        assertThat(corruptClaim.path("status").asText())
                .isIn(AppConstants.PREVIEW_STATUS_STARTING, AppConstants.PREVIEW_STATUS_RUNNING);
        Map<String, Object> corruptClaimRow = dbPreviewRow(corrupt.templateId());
        assertThat(corruptClaimRow.get("status")).isIn(AppConstants.PREVIEW_STATUS_STARTING,
                AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(corruptClaimRow.get("error_code")).as("claim clears error_code before starting").isNull();
        assertThat(corruptClaimRow.get("last_error")).as("claim clears last_error before starting").isNull();
        JsonNode corruptRecovered = AppConstants.PREVIEW_STATUS_RUNNING.equals(corruptClaim.path("status").asText())
                ? corruptClaim
                : waitForRunning(corrupt.templateId(), tokenA, START_TIMEOUT_MILLIS);
        assertThat(corruptRecovered.path("port").asInt()).isEqualTo(corruptPort);
        assertThat(containerRunning("hh-tpl-" + corrupt.templateId())).isTrue();
        assertThat(getAbsolute("http://127.0.0.1:" + corruptPort + "/").body()).contains(corrupt.marker());
        Map<String, Object> corruptFixed = dbPreviewRow(corrupt.templateId());
        assertThat(corruptFixed.get("status")).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(corruptFixed.get("error_code")).isNull();
        assertThat(corruptFixed.get("last_error")).isNull();
        assertThat(corruptFixed.get("tree_hash")).isEqualTo(corrupt.treeHash());

        // ---- (b) MISSING snapshot before the first experience: synthetic ERROR/A020012, no row/port/container ----
        DirectTemplate missing = createDirectTemplate(userAId, "ITBT 缺失模板", "missing", "ITBT_MISSING_" + suffix);
        Files.delete(missing.snapshotFile());
        JsonNode missingEnsure = ensureTemplatePreview(missing.templateId(), tokenA);
        assertThat(missingEnsure.path("status").asText()).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(missingEnsure.path("errorCode").asText()).isEqualTo(AppErrorCode.APP_TEMPLATE_UNAVAILABLE.code());
        assertThat(missingEnsure.path("lastError").asText()).isEqualTo(A020012_MESSAGE);
        assertThat(missingEnsure.path("templateId").asText()).isEqualTo(missing.templateId());
        assertThat(missingEnsure.path("url").isNull() || missingEnsure.path("url").isMissingNode()).isTrue();
        assertThat(missingEnsure.path("port").isNull() || missingEnsure.path("port").isMissingNode()).isTrue();
        assertThat(dbPreviewRow(missing.templateId())).isNull();
        assertThat(containerExists("hh-tpl-" + missing.templateId())).isFalse();
        assertThat(previewService.previewRoot().resolve(missing.templateId())).doesNotExist();

        // ---- (c) RUNNING preview whose snapshot disappears: ensure -> ERROR/A020012 + container removed ----
        Files.delete(mainSnapshotFile);
        JsonNode goneEnsure = ensureTemplatePreview(mainTemplateId, tokenA);
        assertThat(goneEnsure.path("status").asText())
                .as("missing snapshot with an existing row -> ERROR immediately").isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(goneEnsure.path("errorCode").asText()).isEqualTo(AppErrorCode.APP_TEMPLATE_UNAVAILABLE.code());
        assertThat(goneEnsure.path("lastError").asText()).isEqualTo(A020012_MESSAGE);
        assertThat(goneEnsure.path("port").asInt()).isEqualTo(previewPort);
        assertThat(goneEnsure.path("url").asText()).isEqualTo("http://127.0.0.1:" + previewPort);
        Map<String, Object> goneRow = dbPreviewRow(mainTemplateId);
        assertThat(goneRow.get("status")).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(goneRow.get("error_code")).isEqualTo(AppErrorCode.APP_TEMPLATE_UNAVAILABLE.code());
        assertThat(goneRow.get("last_error")).isEqualTo(A020012_MESSAGE);
        assertThat(goneRow.get("container_id")).isNull();
        assertThat(containerExists(mainContainer)).as("ERROR rows must not hold a running container").isFalse();
        assertThat(previewService.previewOutput(mainTemplateId)).as("preview workspace is retained for retry")
                .isDirectory();

        // Snapshot restored -> ensure resumes on the same port and serves the page again.
        Files.write(mainSnapshotFile, mainSnapshotBytes);
        JsonNode mainRecovered = ensureRunning(mainTemplateId);
        assertThat(mainRecovered.path("port").asInt()).isEqualTo(previewPort);
        assertThat(containerRunning(mainContainer)).isTrue();
        assertThat(getAbsolute("http://127.0.0.1:" + previewPort + "/").body()).contains(mainMarker);

        // ---- (d) reconcile with the snapshot missing: ERROR/A020012 + container removed; restore recovers ----
        Files.delete(mainSnapshotFile);
        previewService.reconcileOnStartup();
        Map<String, Object> reconciledGone = dbPreviewRow(mainTemplateId);
        assertThat(reconciledGone.get("status")).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(reconciledGone.get("error_code")).isEqualTo(AppErrorCode.APP_TEMPLATE_UNAVAILABLE.code());
        assertThat(reconciledGone.get("last_error")).isEqualTo(A020012_MESSAGE);
        assertThat(reconciledGone.get("container_id")).isNull();
        assertThat(containerExists(mainContainer)).isFalse();
        Files.write(mainSnapshotFile, mainSnapshotBytes);
        ensureRunning(mainTemplateId);
        assertThat(number(dbPreviewRow(mainTemplateId), "host_port")).isEqualTo(previewPort);
        assertThat(containerRunning(mainContainer)).isTrue();
        assertThat(getAbsolute("http://127.0.0.1:" + previewPort + "/").body()).contains(mainMarker);
    }

    // ==================================================================
    // 10. two users use templates concurrently -> isolated apps/workspaces/versions/containers/ports
    // ==================================================================

    @Test
    @Order(10)
    void concurrentUseTemplateByTwoUsersCreatesIsolatedApplications() throws Exception {
        assumeFixtures();
        DirectTemplate useA = createDirectTemplate(userAId, "ITBT 使用模板 A", "usea", "ITBT_USE_A_" + suffix);
        DirectTemplate useB = createDirectTemplate(userBId, "ITBT 使用模板 B", "useb", "ITBT_USE_B_" + suffix);
        byte[] snapshotABytes = Files.readAllBytes(useA.snapshotFile());
        byte[] snapshotBBytes = Files.readAllBytes(useB.snapshotFile());
        ensureRunning(mainTemplateId);
        String mainContainer = "hh-tpl-" + mainTemplateId;
        int mainPort = number(dbPreviewRow(mainTemplateId), "host_port");
        int tplContainersBefore = nonEmptyLines(runProcess(30, "docker", "ps", "-a",
                "--filter", "label=hh.app.kind=template-preview", "--format", "{{.Names}}").output()).size();
        int previewRowsBefore = count("SELECT count(*) FROM t_app_template_preview");

        // Two users click "use this template" at the same moment.
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch go = new CountDownLatch(1);
        HttpResult resultA;
        HttpResult resultB;
        try {
            Future<HttpResult> futureA = pool.submit((Callable<HttpResult>) () -> {
                ready.countDown();
                assertThat(go.await(20, TimeUnit.SECONDS)).isTrue();
                return post("/apps", tokenA, "{\"name\":\"ITBT 使用A应用\",\"templateId\":\"" + useA.templateId() + "\"}");
            });
            Future<HttpResult> futureB = pool.submit((Callable<HttpResult>) () -> {
                ready.countDown();
                assertThat(go.await(20, TimeUnit.SECONDS)).isTrue();
                return post("/apps", tokenB, "{\"name\":\"ITBT 使用B应用\",\"templateId\":\"" + useB.templateId() + "\"}");
            });
            assertThat(ready.await(20, TimeUnit.SECONDS)).isTrue();
            go.countDown();
            resultA = futureA.get(120, TimeUnit.SECONDS);
            resultB = futureB.get(120, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
        }
        assertThat(resultA.status()).as("create A status body=%s", truncate(resultA.body())).isEqualTo(200);
        assertThat(resultB.status()).as("create B status body=%s", truncate(resultB.body())).isEqualTo(200);
        JsonNode bodyA = json(resultA);
        JsonNode bodyB = json(resultB);
        assertThat(bodyA.path("code").asText()).as("create A body=%s", truncate(resultA.body())).isEqualTo("0");
        assertThat(bodyB.path("code").asText()).as("create B body=%s", truncate(resultB.body())).isEqualTo("0");
        JsonNode dataA = bodyA.path("data");
        JsonNode dataB = bodyB.path("data");
        String appA = dataA.path("appId").asText();
        String appB = dataB.path("appId").asText();
        trackApp(appA);
        trackApp(appB);
        assertThat(appA).isNotBlank();
        assertThat(appB).isNotBlank();
        assertThat(appA).isNotEqualTo(appB);
        assertThat(dataA.path("template").asText()).isEqualTo(useA.templateId());
        assertThat(dataA.path("templateName").asText()).isEqualTo(useA.name());
        assertThat(dataB.path("template").asText()).isEqualTo(useB.templateId());
        assertThat(dataB.path("templateName").asText()).isEqualTo(useB.name());
        assertThat(dataA.path("versionNo").asInt()).isZero();
        assertThat(dataB.path("versionNo").asInt()).isZero();
        String versionA = dataA.path("versionId").asText();
        String versionB = dataB.path("versionId").asText();
        assertThat(versionA).isNotBlank();
        assertThat(versionB).isNotBlank();
        assertThat(versionA).isNotEqualTo(versionB);
        assertThat(dataA.path("preview").path("status").asText())
                .as("app A preview: %s", truncate(resultA.body())).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(dataB.path("preview").path("status").asText())
                .as("app B preview: %s", truncate(resultB.body())).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        int portA = dataA.path("preview").path("port").asInt();
        int portB = dataB.path("preview").path("port").asInt();
        assertThat(portA).isBetween(appProperties.getPreviewPortMin(), appProperties.getPreviewPortMax());
        assertThat(portB).isBetween(appProperties.getPreviewPortMin(), appProperties.getPreviewPortMax());
        assertThat(portA).isNotEqualTo(portB);
        assertThat(portA).isNotEqualTo(mainPort);
        assertThat(portB).isNotEqualTo(mainPort);

        // Independent workspaces restored from each user's own template snapshot.
        Path wsA = workspaceProperties.roomPath(userAId, appA).resolve("output");
        Path wsB = workspaceProperties.roomPath(userBId, appB).resolve("output");
        assertThat(wsA).isDirectory();
        assertThat(wsB).isDirectory();
        assertThat(wsA).isNotEqualTo(wsB);
        assertThat(wsA.startsWith(workspaceProperties.basePath().resolve(AppConstants.TEMPLATE_PREVIEW_DIR))).isFalse();
        assertThat(wsB.startsWith(workspaceProperties.basePath().resolve(AppConstants.TEMPLATE_PREVIEW_DIR))).isFalse();
        assertThat(Files.readString(wsA.resolve("server.js"))).contains(useA.marker());
        assertThat(Files.readString(wsB.resolve("server.js"))).contains(useB.marker());

        // Independent app preview containers, labelled as app previews (never template previews).
        assertThat(containerRunning("hh-app-" + appA)).isTrue();
        assertThat(containerRunning("hh-app-" + appB)).isTrue();
        JsonNode labelsA = JSON.readTree(dockerInspect("{{json .Config.Labels}}", "hh-app-" + appA));
        assertThat(labelsA.path("hh.app.kind").asText()).isEqualTo(AppConstants.APP_KIND);
        assertThat(labelsA.path("hh.app.id").asText()).isEqualTo(appA);
        assertThat(labelsA.path("hh.app.user").asText()).isEqualTo(userAId);
        JsonNode labelsB = JSON.readTree(dockerInspect("{{json .Config.Labels}}", "hh-app-" + appB));
        assertThat(labelsB.path("hh.app.kind").asText()).isEqualTo(AppConstants.APP_KIND);
        assertThat(labelsB.path("hh.app.id").asText()).isEqualTo(appB);
        assertThat(labelsB.path("hh.app.user").asText()).isEqualTo(userBId);

        // Rows: separate rooms, versions anchored to each template, separate preview ports.
        Map<String, Object> roomA = one("SELECT owner_id, title, room_type, app_template, app_template_name, "
                + "active_version_id FROM t_chat_room WHERE id = ?", appA);
        assertThat(roomA.get("owner_id")).isEqualTo(userAId);
        assertThat(roomA.get("title")).isEqualTo("ITBT 使用A应用");
        assertThat(roomA.get("room_type")).isEqualTo(AppConstants.ROOM_TYPE_APP);
        assertThat(roomA.get("app_template")).isEqualTo(useA.templateId());
        assertThat(roomA.get("app_template_name")).isEqualTo(useA.name());
        assertThat(roomA.get("active_version_id")).isEqualTo(versionA);
        Map<String, Object> roomB = one("SELECT owner_id, title, room_type, app_template, app_template_name, "
                + "active_version_id FROM t_chat_room WHERE id = ?", appB);
        assertThat(roomB.get("owner_id")).isEqualTo(userBId);
        assertThat(roomB.get("title")).isEqualTo("ITBT 使用B应用");
        assertThat(roomB.get("room_type")).isEqualTo(AppConstants.ROOM_TYPE_APP);
        assertThat(roomB.get("app_template")).isEqualTo(useB.templateId());
        assertThat(roomB.get("app_template_name")).isEqualTo(useB.name());
        assertThat(roomB.get("active_version_id")).isEqualTo(versionB);
        Map<String, Object> verA = one("SELECT id, version_no, summary, tree_hash, file_count FROM t_app_version "
                + "WHERE room_id = ?", appA);
        assertThat(verA.get("id")).isEqualTo(versionA);
        assertThat(number(verA, "version_no")).isZero();
        assertThat(verA.get("summary")).isEqualTo("应用模板：" + useA.name());
        assertThat(verA.get("tree_hash")).isEqualTo(useA.treeHash());
        Map<String, Object> verB = one("SELECT id, version_no, summary, tree_hash, file_count FROM t_app_version "
                + "WHERE room_id = ?", appB);
        assertThat(verB.get("id")).isEqualTo(versionB);
        assertThat(number(verB, "version_no")).isZero();
        assertThat(verB.get("summary")).isEqualTo("应用模板：" + useB.name());
        assertThat(verB.get("tree_hash")).isEqualTo(useB.treeHash());
        assertThat(verA.get("tree_hash")).isNotEqualTo(verB.get("tree_hash"));
        Map<String, Object> previewA = one("SELECT status, host_port, container_name, preview_url FROM t_app_preview "
                + "WHERE room_id = ?", appA);
        assertThat(previewA.get("status")).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(number(previewA, "host_port")).isEqualTo(portA);
        assertThat(previewA.get("container_name")).isEqualTo("hh-app-" + appA);
        assertThat(previewA.get("preview_url")).isEqualTo("http://127.0.0.1:" + portA);
        Map<String, Object> previewB = one("SELECT status, host_port, container_name, preview_url FROM t_app_preview "
                + "WHERE room_id = ?", appB);
        assertThat(previewB.get("status")).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(number(previewB, "host_port")).isEqualTo(portB);
        assertThat(previewB.get("container_name")).isEqualTo("hh-app-" + appB);
        assertThat(previewB.get("preview_url")).isEqualTo("http://127.0.0.1:" + portB);
        assertThat(getAbsolute("http://127.0.0.1:" + portA + "/").body()).contains(useA.marker());
        assertThat(getAbsolute("http://127.0.0.1:" + portB + "/").body()).contains(useB.marker());

        // "Use template" never starts/creates a template preview or touches the existing one.
        assertThat(count("SELECT count(*) FROM t_app_template_preview WHERE template_id IN (?, ?)",
                useA.templateId(), useB.templateId())).isZero();
        assertThat(containerExists("hh-tpl-" + useA.templateId())).isFalse();
        assertThat(containerExists("hh-tpl-" + useB.templateId())).isFalse();
        assertThat(count("SELECT count(*) FROM t_app_template_preview")).isEqualTo(previewRowsBefore);
        int tplContainersAfter = nonEmptyLines(runProcess(30, "docker", "ps", "-a",
                "--filter", "label=hh.app.kind=template-preview", "--format", "{{.Names}}").output()).size();
        assertThat(tplContainersAfter).as("template preview containers unchanged by using templates")
                .isEqualTo(tplContainersBefore);
        assertThat(containerRunning(mainContainer)).isTrue();
        assertThat(number(dbPreviewRow(mainTemplateId), "host_port")).isEqualTo(mainPort);

        // Template snapshots/templates are read-only and still intact.
        assertThat(Files.readAllBytes(useA.snapshotFile())).containsExactly(snapshotABytes);
        assertThat(Files.readAllBytes(useB.snapshotFile())).containsExactly(snapshotBBytes);
        assertThat(count("SELECT count(*) FROM t_app_template WHERE id IN (?, ?)",
                useA.templateId(), useB.templateId())).isEqualTo(2);

        // Each user's app list only shows their own app.
        assertThat(appIds(tokenA)).contains(appA).doesNotContain(appB);
        assertThat(appIds(tokenB)).contains(appB).doesNotContain(appA);

        // Delete both apps: application resources are removed; templates/snapshots survive.
        assertThat(json(delete("/apps/" + appA, tokenA)).path("code").asText()).isEqualTo("0");
        assertThat(json(delete("/apps/" + appB, tokenB)).path("code").asText()).isEqualTo("0");
        assertThat(containerExists("hh-app-" + appA)).isFalse();
        assertThat(containerExists("hh-app-" + appB)).isFalse();
        assertThat(workspaceProperties.roomPath(userAId, appA)).doesNotExist();
        assertThat(workspaceProperties.roomPath(userBId, appB)).doesNotExist();
        assertThat(count("SELECT count(*) FROM t_chat_room WHERE id IN (?, ?) AND deleted = 0", appA, appB)).isZero();
        assertThat(count("SELECT count(*) FROM t_chat_room WHERE id IN (?, ?) AND deleted = 1", appA, appB))
                .as("app rooms are logically deleted").isEqualTo(2);
        assertThat(count("SELECT count(*) FROM t_app_version WHERE room_id IN (?, ?)", appA, appB)).isZero();
        assertThat(count("SELECT count(*) FROM t_app_preview WHERE room_id IN (?, ?)", appA, appB)).isZero();
        assertThat(Files.readAllBytes(useA.snapshotFile())).containsExactly(snapshotABytes);
        assertThat(Files.readAllBytes(useB.snapshotFile())).containsExactly(snapshotBBytes);
        assertThat(count("SELECT count(*) FROM t_app_template WHERE id IN (?, ?)",
                useA.templateId(), useB.templateId())).isEqualTo(2);
        assertThat(appIds(tokenA)).doesNotContain(appA);
        assertThat(appIds(tokenB)).doesNotContain(appB);
        assertThat(containerRunning(mainContainer)).isTrue();
    }

    // ==================================================================
    // 11. removeTemplatePreview contract: container/volume/workspace/row removed,
    //     template row/snapshot/thumbnail untouched, port reusable afterwards
    // ==================================================================

    @Test
    @Order(11)
    void removeTemplatePreviewCleansPreviewResourcesButNeverTemplateFiles() throws Exception {
        assumeFixtures();
        DirectTemplate target = createDirectTemplate(userAId, "ITBT 删除契约模板", "remove", "ITBT_REMOVE_" + suffix);
        byte[] snapshotBytes = Files.readAllBytes(target.snapshotFile());
        ensureRunning(target.templateId());
        String containerName = "hh-tpl-" + target.templateId();
        Map<String, Object> row = dbPreviewRow(target.templateId());
        assertThat(row.get("status")).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        int previewPort = number(row, "host_port");
        assertThat(containerRunning(containerName)).isTrue();
        assertThat(volumeExists(containerName + "-modules")).isTrue();
        Path previewDir = previewService.previewRoot().resolve(target.templateId());
        assertThat(previewDir).isDirectory();
        assertThat(target.thumbnailFile()).isRegularFile();

        previewService.removeTemplatePreview(target.templateId());

        assertThat(dbPreviewRow(target.templateId())).isNull();
        assertThat(containerExists(containerName)).isFalse();
        assertThat(volumeExists(containerName + "-modules")).isFalse();
        assertThat(previewDir).doesNotExist();
        // Template row, snapshot and thumbnail are never touched by preview cleanup.
        assertThat(count("SELECT count(*) FROM t_app_template WHERE id = ?", target.templateId())).isEqualTo(1);
        assertThat(target.snapshotFile()).isRegularFile();
        assertThat(Files.readAllBytes(target.snapshotFile())).containsExactly(snapshotBytes);
        assertThat(target.thumbnailFile()).isRegularFile();
        assertThat(json(get("/app-templates/" + target.templateId(), tokenA)).path("code").asText()).isEqualTo("0");

        // The port returns to the allocator pool and the template can be experienced again.
        JsonNode recreated = ensureRunning(target.templateId());
        assertThat(recreated.path("status").asText()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(containerRunning(containerName)).isTrue();
        assertThat(count("SELECT count(*) FROM t_app_template_preview WHERE template_id = ?", target.templateId()))
                .isEqualTo(1);
        assertThat(getAbsolute("http://127.0.0.1:" + recreated.path("port").asInt() + "/").body())
                .contains(target.marker());
        assertThat(previewPort).isBetween(appProperties.getPreviewPortMin(), appProperties.getPreviewPortMax());
    }

    // ==================================================================
    // helpers: fixtures
    // ==================================================================

    private record DirectTemplate(String templateId, String name, String treeHash, Path snapshotFile,
                                  Path thumbnailFile, String marker) {
    }

    private record ProcessResult(int exitCode, String output) {
    }

    private record HttpResult(int status, String body, HttpHeaders headers) {
    }

    private void assumeFixtures() {
        Assumptions.assumeTrue(fixturesReady,
                "prerequisite fixture creation (order 1) did not run or was skipped");
        Assumptions.assumeTrue(dockerImageExists(),
                "runtime image " + RUNTIME_IMAGE + " is not built; template preview assertions skipped");
    }

    private void insertDefaultModel(String userId, String tag) {
        jdbc.update("INSERT INTO t_model_config (id, user_id, name, provider, api_key, endpoint_url, model_name, enabled, deleted) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, 1, 0)",
                "itbt-tpl-model-" + tag + "-" + suffix, userId, "IT Mock Model", "openai",
                "sk-it-test-not-a-real-key-000000", "http://127.0.0.1:1/v1", "it-mock-model");
    }

    /**
     * Creates a real template row + real tar.gz snapshot (via {@link AppSnapshotSupport#createSnapshot})
     * + thumbnail for a lightweight Node HTTP project carrying a unique page marker.
     */
    private DirectTemplate createDirectTemplate(String userId, String name, String tag, String marker) throws IOException {
        String templateId = "itbt-tpl-" + suffix + "-" + tag;
        Path projectDir = projectRoot.resolve(templateId);
        writeMiniPreviewProject(projectDir, marker);
        Path snapshotFile = templateService.templateSnapshotFile(userId, templateId);
        Files.deleteIfExists(snapshotFile);
        SnapshotResult snapshot = snapshotSupport.createSnapshot(projectDir, snapshotFile);
        Path thumbnailFile = templateService.templateRoot().resolve(userId).resolve(templateId).resolve("thumbnail.png");
        Files.createDirectories(thumbnailFile.getParent());
        Files.write(thumbnailFile, TINY_PNG);
        Date now = new Date();
        templateMapper.insert(AppTemplateDO.builder()
                .id(templateId)
                .userId(userId)
                .name(name)
                .snapshotPath("_templates/" + userId + "/" + templateId + ".tar.gz")
                .treeHash(snapshot.treeHash())
                .fileCount(snapshot.fileCount())
                .sizeBytes(snapshot.sizeBytes())
                .thumbnailPath(userId + "/" + templateId + "/thumbnail.png")
                .createTime(now)
                .updateTime(now)
                .build());
        trackTemplate(userId, templateId);
        return new DirectTemplate(templateId, name, snapshot.treeHash(), snapshotFile, thumbnailFile, marker);
    }

    private void trackTemplate(String userId, String templateId) {
        trackedTemplates.put(templateId, userId);
    }

    private void trackApp(String appId) {
        if (appId != null && !appId.isBlank() && !createdAppIds.contains(appId)) {
            createdAppIds.add(appId);
        }
    }

    /**
     * Real lightweight preview project: {@code npm ci} (no dependencies) + {@code npm run dev}
     * starts a Node HTTP server on APP_PORT serving a page with the unique marker and
     * {@code <div id="root">}. Keeps every cold start real but fast and deterministic.
     */
    private static void writeMiniPreviewProject(Path projectDir, String marker) throws IOException {
        Files.createDirectories(projectDir);
        Files.writeString(projectDir.resolve("package.json"),
                "{\"name\":\"itbt-preview-app\",\"private\":true,\"version\":\"0.0.0\","
                        + "\"scripts\":{\"dev\":\"node server.js\"}}\n", StandardCharsets.UTF_8);
        Files.writeString(projectDir.resolve("package-lock.json"),
                "{\"name\":\"itbt-preview-app\",\"version\":\"0.0.0\",\"lockfileVersion\":3,\"requires\":true,"
                        + "\"packages\":{\"\":{\"name\":\"itbt-preview-app\",\"version\":\"0.0.0\"}}}\n",
                StandardCharsets.UTF_8);
        String serverJs = "const http = require('http');\n"
                + "const args = process.argv.slice(2);\n"
                + "let port = Number(process.env.APP_PORT || 5173);\n"
                + "const i = args.indexOf('--port');\n"
                + "if (i >= 0 && args[i + 1]) port = Number(args[i + 1]);\n"
                + "const server = http.createServer((req, res) => {\n"
                + "  res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8' });\n"
                + "  res.end('<!doctype html><html><head><title>ITBT Preview</title></head>"
                + "<body><div id=\"root\">" + marker + "</div></body></html>');\n"
                + "});\n"
                + "server.listen(port, '0.0.0.0', () => console.log('itbt preview listening on ' + port));\n";
        Files.writeString(projectDir.resolve("server.js"), serverJs, StandardCharsets.UTF_8);
    }

    private void ensureTemplateThumbnail(String userId, String templateId) throws IOException {
        Path thumbnail = templateService.templateRoot().resolve(userId).resolve(templateId).resolve("thumbnail.png");
        if (!Files.isRegularFile(thumbnail)) {
            Files.createDirectories(thumbnail.getParent());
            Files.write(thumbnail, TINY_PNG);
        }
        String relative = userId + "/" + templateId + "/thumbnail.png";
        jdbc.update("UPDATE t_app_template SET thumbnail_path = ? WHERE id = ? "
                + "AND (thumbnail_path IS NULL OR thumbnail_path = '')", relative, templateId);
    }

    // ==================================================================
    // helpers: JSON API / template preview calls
    // ==================================================================

    private JsonNode createApp(String token, String name, String templateId) {
        String payload = "{\"name\":\"" + name + "\",\"templateId\":\"" + templateId + "\"}";
        HttpResult result = post("/apps", token, payload);
        assertThat(result.status()).as("POST /apps status body=%s", truncate(result.body())).isEqualTo(200);
        JsonNode body = json(result);
        assertThat(body.path("code").asText()).as("POST /apps body=%s", truncate(result.body())).isEqualTo("0");
        trackApp(body.path("data").path("appId").asText());
        return body.path("data");
    }

    private JsonNode ensureTemplatePreview(String templateId, String token) {
        HttpResult result = get("/app-templates/" + templateId + "/preview", token);
        assertThat(result.status()).as("ensure preview status").isEqualTo(200);
        assertThat(result.headers().firstValue("cache-control").orElse(""))
                .as("ensure preview must be no-store").contains("no-store");
        JsonNode body = json(result);
        assertThat(body.path("code").asText()).as("ensure preview body=%s", truncate(result.body())).isEqualTo("0");
        return body.path("data");
    }

    private JsonNode viewTemplatePreview(String templateId, String token) {
        HttpResult result = get("/app-templates/" + templateId + "/preview?refresh=false", token);
        assertThat(result.status()).as("view preview status").isEqualTo(200);
        assertThat(result.headers().firstValue("cache-control").orElse(""))
                .as("view preview must be no-store").contains("no-store");
        JsonNode body = json(result);
        assertThat(body.path("code").asText()).as("view preview body=%s", truncate(result.body())).isEqualTo("0");
        return body.path("data");
    }

    private JsonNode ensureRunning(String templateId) throws Exception {
        JsonNode data = ensureTemplatePreview(templateId, tokenA);
        if (AppConstants.PREVIEW_STATUS_RUNNING.equals(data.path("status").asText())) {
            return data;
        }
        assertThat(data.path("status").asText())
                .as("initial ensure status must be STARTING or RUNNING: %s", truncate(data.toString()))
                .isIn(AppConstants.PREVIEW_STATUS_STARTING, AppConstants.PREVIEW_STATUS_RUNNING);
        return waitForRunning(templateId, tokenA, START_TIMEOUT_MILLIS);
    }

    private JsonNode waitForRunning(String templateId, String token, long timeoutMillis) {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        JsonNode last = null;
        long started = System.currentTimeMillis();
        while (System.currentTimeMillis() < deadline) {
            HttpResult result = get("/app-templates/" + templateId + "/preview?refresh=false", token);
            assertThat(result.status()).isEqualTo(200);
            JsonNode body = json(result);
            assertThat(body.path("code").asText()).as("view body=%s", truncate(result.body())).isEqualTo("0");
            last = body.path("data");
            String status = last.path("status").asText();
            if (AppConstants.PREVIEW_STATUS_RUNNING.equals(status)) {
                return last;
            }
            if (AppConstants.PREVIEW_STATUS_ERROR.equals(status)) {
                throw new AssertionError("template preview " + templateId + " failed to start after "
                        + (System.currentTimeMillis() - started) + "ms: " + truncate(result.body()));
            }
            sleep(600L);
        }
        throw new AssertionError("timed out waiting for template preview " + templateId
                + " to reach RUNNING; last=" + last);
    }

    private JsonNode waitForTerminal(String templateId, long timeoutMillis) {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        JsonNode last = null;
        while (System.currentTimeMillis() < deadline) {
            last = viewTemplatePreview(templateId, tokenA);
            String status = last.path("status").asText();
            if (AppConstants.PREVIEW_STATUS_RUNNING.equals(status)
                    || AppConstants.PREVIEW_STATUS_ERROR.equals(status)) {
                return last;
            }
            sleep(500L);
        }
        throw new AssertionError("timed out waiting for template preview " + templateId
                + " to reach a terminal state; last=" + last);
    }

    private void updateLastActive(String templateId, Date lastActive) {
        jdbc.update("UPDATE t_app_template_preview SET last_active_time = ? WHERE template_id = ?",
                lastActive, templateId);
    }

    /** Stops every RUNNING preview owned by this test class via the real idle-cleanup path. */
    private void stopAllOurPreviews() {
        Date old = new Date(System.currentTimeMillis() - 3_600_000L);
        for (String templateId : trackedTemplates.keySet()) {
            jdbc.update("UPDATE t_app_template_preview SET last_active_time = ? "
                    + "WHERE template_id = ? AND status = 'RUNNING'", old, templateId);
        }
        previewService.cleanupIdleTemplatePreviews();
        int active = 0;
        for (String templateId : trackedTemplates.keySet()) {
            active += count("SELECT count(*) FROM t_app_template_preview WHERE template_id = ? "
                    + "AND status IN ('RUNNING','STARTING')", templateId);
        }
        assertThat(active).as("all our template previews must be stopped before a capacity scenario").isZero();
    }

    // ==================================================================
    // helpers: DB
    // ==================================================================

    private Map<String, Object> one(String sql, Object... args) {
        List<Map<String, Object>> rows = jdbc.queryForList(sql, args);
        assertThat(rows).as("expected exactly one row for: %s", sql).hasSize(1);
        return rows.get(0);
    }

    private Map<String, Object> rowOrNull(String sql, Object... args) {
        List<Map<String, Object>> rows = jdbc.queryForList(sql, args);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private int count(String sql, Object... args) {
        Integer value = jdbc.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    private Map<String, Object> dbPreviewRow(String templateId) {
        return rowOrNull("SELECT * FROM t_app_template_preview WHERE template_id = ?", templateId);
    }

    private static int number(Map<String, Object> row, String column) {
        Object value = row.get(column);
        assertThat(value).as("column %s", column).isInstanceOf(Number.class);
        return ((Number) value).intValue();
    }

    private static Long timeMillis(Map<String, Object> row, String column) {
        Object value = row.get(column);
        if (value == null) {
            return null;
        }
        assertThat(value).as("column %s", column).isInstanceOf(Date.class);
        return ((Date) value).getTime();
    }

    private static Timestamp timestamp(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Timestamp ts) {
            return ts;
        }
        return new Timestamp(((Date) value).getTime());
    }

    private long[] appDataCounts() {
        return new long[] {
                count("SELECT count(*) FROM t_chat_room WHERE owner_id IN (?, ?)", userAId, userBId),
                count("SELECT count(*) FROM t_chat_message WHERE room_id IN "
                        + "(SELECT id FROM t_chat_room WHERE owner_id IN (?, ?))", userAId, userBId),
                count("SELECT count(*) FROM t_app_version WHERE room_id IN "
                        + "(SELECT id FROM t_chat_room WHERE owner_id IN (?, ?))", userAId, userBId),
                count("SELECT count(*) FROM t_app_run WHERE room_id IN "
                        + "(SELECT id FROM t_chat_room WHERE owner_id IN (?, ?))", userAId, userBId),
                count("SELECT count(*) FROM t_app_run_event WHERE app_id IN "
                        + "(SELECT id FROM t_chat_room WHERE owner_id IN (?, ?)) OR run_id IN "
                        + "(SELECT r.id FROM t_app_run r JOIN t_chat_room c ON r.room_id = c.id "
                        + "WHERE c.owner_id IN (?, ?))", userAId, userBId, userAId, userBId),
                count("SELECT count(*) FROM t_app_preview WHERE room_id IN "
                        + "(SELECT id FROM t_chat_room WHERE owner_id IN (?, ?))", userAId, userBId),
                count("SELECT count(*) FROM t_app_template WHERE user_id IN (?, ?)", userAId, userBId),
                count("SELECT count(*) FROM t_agent WHERE user_id IN (?, ?)", userAId, userBId)
        };
    }

    private List<String> appIds(String token) {
        JsonNode body = json(get("/apps", token));
        assertThat(body.path("code").asText()).isEqualTo("0");
        List<String> ids = new ArrayList<>();
        body.path("data").forEach(node -> ids.add(node.path("id").asText()));
        return ids;
    }

    // ==================================================================
    // helpers: Docker / process
    // ==================================================================

    private String docker(String... args) {
        String[] command = new String[args.length + 1];
        command[0] = "docker";
        System.arraycopy(args, 0, command, 1, args.length);
        ProcessResult result = runProcess(60, command);
        assertThat(result.exitCode()).as("docker %s -> %s", String.join(" ", args), result.output()).isZero();
        return result.output().trim();
    }

    private String dockerInspect(String format, String containerName) {
        return docker("inspect", "--format", format, containerName);
    }

    private boolean dockerImageExists() {
        return runProcess(20, "docker", "image", "inspect", RUNTIME_IMAGE).exitCode() == 0;
    }

    private boolean containerExists(String name) {
        return runProcess(20, "docker", "container", "inspect", "--format", "{{.Name}}", name).exitCode() == 0;
    }

    private boolean containerRunning(String name) {
        ProcessResult result = runProcess(20, "docker", "container", "inspect", "--format", "{{.State.Running}}", name);
        return result.exitCode() == 0 && "true".equalsIgnoreCase(lastNonEmptyLine(result.output()));
    }

    private boolean volumeExists(String name) {
        return runProcess(20, "docker", "volume", "inspect", name).exitCode() == 0;
    }

    private List<String> templatePreviewContainerNames(String templateId) {
        ProcessResult result = runProcess(30, "docker", "ps", "-a",
                "--filter", "label=hh.app.managed=true",
                "--filter", "label=hh.app.kind=template-preview",
                "--filter", "label=hh.app.id=" + templateId,
                "--format", "{{.Names}}");
        assertThat(result.exitCode()).as("docker ps -> %s", result.output()).isZero();
        return nonEmptyLines(result.output());
    }

    private static List<String> nonEmptyLines(String output) {
        List<String> lines = new ArrayList<>();
        if (output == null) {
            return lines;
        }
        for (String line : output.split("\\R")) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty()) {
                lines.add(trimmed);
            }
        }
        return lines;
    }

    private static String lastNonEmptyLine(String output) {
        List<String> lines = nonEmptyLines(output);
        return lines.isEmpty() ? "" : lines.get(lines.size() - 1);
    }

    private static List<String> listDirNames(Path dir) throws IOException {
        if (!Files.isDirectory(dir)) {
            return List.of();
        }
        try (Stream<Path> children = Files.list(dir)) {
            return children.map(path -> path.getFileName().toString()).toList();
        }
    }

    private static ProcessResult runProcess(long timeoutSeconds, String... command) {
        Process process = null;
        try {
            process = new ProcessBuilder(command).redirectErrorStream(true).start();
            boolean finished = process.waitFor(timeoutSeconds, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                return new ProcessResult(-1, "timeout");
            }
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            return new ProcessResult(process.exitValue(), output);
        } catch (Exception ex) {
            if (process != null) {
                process.destroyForcibly();
            }
            return new ProcessResult(-1, String.valueOf(ex.getMessage()));
        }
    }

    // ==================================================================
    // helpers: HTTP / JSON / login
    // ==================================================================

    private String login(String username, String password) {
        HttpResult result = post("/auth/login", null,
                "{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}");
        assertThat(result.status()).as("login status for %s: %s", username, truncate(result.body())).isEqualTo(200);
        JsonNode body = json(result);
        assertThat(body.path("code").asText()).as("login result: %s", truncate(result.body())).isEqualTo("0");
        return body.path("data").path("token").asText();
    }

    private HttpResult get(String path, String token) {
        return send("GET", path, token, null);
    }

    private HttpResult post(String path, String token, String jsonBody) {
        return send("POST", path, token, jsonBody);
    }

    private HttpResult delete(String path, String token) {
        return send("DELETE", path, token, null);
    }

    private HttpResult send(String method, String path, String token, String jsonBody) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/hh" + path))
                .timeout(Duration.ofSeconds(90));
        if (token != null) {
            builder.header("satoken", token);
        }
        if (jsonBody != null) {
            builder.header("Content-Type", "application/json");
            builder.method(method, HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8));
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        }
        try {
            HttpResponse<String> response = http.send(builder.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return new HttpResult(response.statusCode(), response.body(), response.headers());
        } catch (Exception ex) {
            throw new IllegalStateException(method + " " + path + " failed: " + ex.getMessage(), ex);
        }
    }

    private HttpResult getAbsolute(String absoluteUrl) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(absoluteUrl))
                    .timeout(Duration.ofSeconds(15))
                    .GET().build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return new HttpResult(response.statusCode(), response.body(), response.headers());
        } catch (Exception ex) {
            throw new IllegalStateException("GET " + absoluteUrl + " failed: " + ex.getMessage(), ex);
        }
    }

    private static JsonNode json(HttpResult result) {
        try {
            return JSON.readTree(result.body());
        } catch (Exception ex) {
            throw new AssertionError("response is not JSON (status=" + result.status() + "): "
                    + truncate(result.body()), ex);
        }
    }

    private static String truncate(String value) {
        if (value == null) {
            return null;
        }
        return value.length() <= 500 ? value : value.substring(0, 500) + "...";
    }

    // ==================================================================
    // helpers: filesystem / misc
    // ==================================================================

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError("interrupted while sleeping", ex);
        }
    }

    private static void deleteQuietly(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // best-effort cleanup
        }
    }

    private static void deleteRecursively(Path path) {
        if (path == null || !Files.exists(path)) {
            return;
        }
        try (Stream<Path> paths = Files.walk(path)) {
            paths.sorted(Comparator.reverseOrder()).forEach(item -> {
                try {
                    Files.deleteIfExists(item);
                } catch (IOException ignored) {
                    // best-effort cleanup
                }
            });
        } catch (IOException ignored) {
            // best-effort cleanup
        }
    }

    private static void deleteRecursivelyWithRetry(Path path) {
        for (int attempt = 0; attempt < 8 && path != null && Files.exists(path); attempt++) {
            deleteRecursively(path);
            if (!Files.exists(path)) {
                return;
            }
            try {
                Thread.sleep(400L);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    /**
     * Host output must never contain installed node_modules: Docker creates only an empty
     * mount-point directory for the named {@code hh-tpl-{id}-modules} volume, while installed
     * dependencies live inside that volume.
     */
    private static void assertNoInstalledModulesOnHost(Path output) throws IOException {
        Path hostModules = output.resolve("node_modules");
        if (Files.isDirectory(hostModules)) {
            try (Stream<Path> children = Files.list(hostModules)) {
                assertThat(children.count())
                        .as("host preview output/node_modules must not contain installed modules; only an empty "
                                + "Docker volume mount-point directory is tolerated")
                        .isZero();
            }
        }
    }
}
