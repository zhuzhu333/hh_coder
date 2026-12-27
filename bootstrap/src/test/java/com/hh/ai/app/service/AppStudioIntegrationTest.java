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
import com.hh.ai.agent.controller.request.AgentUpdateRequest;
import com.hh.ai.agent.service.AgentService;
import com.hh.ai.app.config.AppProperties;
import com.hh.ai.app.config.AppRecoveryRunner;
import com.hh.ai.app.controller.request.CreateAppRequest;
import com.hh.ai.app.controller.request.SubmitRunRequest;
import com.hh.ai.app.controller.vo.ActivateVersionVO;
import com.hh.ai.app.controller.vo.AppDetailVO;
import com.hh.ai.app.controller.vo.AppPreviewVO;
import com.hh.ai.app.controller.vo.AppRunEventVO;
import com.hh.ai.app.controller.vo.AppRunVO;
import com.hh.ai.app.controller.vo.AppSummaryVO;
import com.hh.ai.app.controller.vo.AppVersionVO;
import com.hh.ai.app.controller.vo.CancelRunVO;
import com.hh.ai.app.controller.vo.CreateAppVO;
import com.hh.ai.app.controller.vo.SubmitRunVO;
import com.hh.ai.app.enums.AppConstants;
import com.hh.ai.app.enums.AppErrorCode;
import com.hh.ai.app.enums.AppEventType;
import com.hh.ai.app.enums.AppRunStatus;
import com.hh.ai.app.support.AppSnapshotSupport;
import com.hh.ai.app.support.TreeStats;
import com.hh.ai.chat.controller.request.ChatRoomCreateRequest;
import com.hh.ai.chat.controller.request.ChatSendRequest;
import com.hh.ai.chat.controller.vo.ChatMessageVO;
import com.hh.ai.chat.controller.vo.ChatRoomVO;
import com.hh.ai.chat.service.ChatRoomService;
import com.hh.ai.config.WorkspaceProperties;
import com.hh.ai.framework.context.LoginUser;
import com.hh.ai.framework.context.UserContext;
import com.hh.ai.framework.exception.ClientException;
import com.hh.ai.framework.exception.ServiceException;
import com.hh.ai.workspace.controller.vo.WorkspaceFileVO;
import com.hh.ai.workspace.service.WorkspaceService;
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
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Real end-to-end backend integration for App Studio (T5): Spring Boot context + real
 * PostgreSQL + real Redis + real starter/snapshot/workspace on disk + real HTTP/SSE stack.
 *
 * <p>Enabled only with {@code HH_DOCKER_TESTS=true} so a plain {@code mvn test} stays hermetic
 * (the class is skipped, not failed). Everything runs against the shared {@code hh_coder}
 * database/Redis on unique test users and cleans up only its own rows, workspace/snapshot
 * directories, Docker containers/volumes and tokens.
 *
 * <p>What is real here: schema initializer, {@link AppService}, {@link AppBuilderAgentService},
 * {@link AppVersionService}, {@link AppSnapshotSupport}, {@link WorkspaceService},
 * {@link AppEventService}, {@link AppRunCoordinator} recovery path, REST controllers, Sa-Token
 * login, SSE replay. What is stubbed: {@link AppRecoveryRunner} is replaced with a Mockito
 * double only so context startup does not reconcile/repair OTHER sessions' rows in the shared
 * database; the recovery logic itself is exercised directly via
 * {@link AppRunCoordinator#recoverInterruptedRuns()}. Docker runtime image
 * {@code hh-coder-app-runtime:local} is used when present, otherwise preview-start assertions
 * are skipped with an explicit assumption and the graceful {@code B020001} failure path is
 * verified instead. No real LLM call is made (the test model points at an unreachable local
 * endpoint; runs in this suite are cancelled/failed before or during generation).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"hh.app.cleanup-interval=PT12H"})
@EnabledIfEnvironmentVariable(named = "HH_DOCKER_TESTS", matches = "true")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class AppStudioIntegrationTest {

    private static final String RUNTIME_IMAGE = "hh-coder-app-runtime:local";
    private static final String PASSWORD = "ItPass123!";
    private static final ObjectMapper JSON = new ObjectMapper();

    @LocalServerPort
    private int port;

    @Autowired
    private AppService appService;
    @Autowired
    private AppBuilderAgentService builderAgentService;
    @Autowired
    private AppRunCoordinator runCoordinator;
    @Autowired
    private AppEventService eventService;
    @Autowired
    private AppVersionService versionService;
    @Autowired
    private AppPreviewService previewService;
    @Autowired
    private WorkspaceService workspaceService;
    @Autowired
    private AppSnapshotSupport snapshotSupport;
    @Autowired
    private ChatRoomService chatRoomService;
    @Autowired
    private AgentService agentService;
    @Autowired
    private WorkspaceProperties workspaceProperties;
    @Autowired
    private AppProperties appProperties;
    @Autowired
    private JdbcTemplate jdbc;

    /**
     * See class Javadoc: prevents startup reconciliation from mutating other sessions' data in
     * the shared dev database; {@link AppRunCoordinator#recoverInterruptedRuns()} is called
     * directly by the recovery test instead. The real Spring context starter is exercised by
     * the dev backend; this test focuses on the App Studio data/HTTP/runtime contracts.
     */
    @MockitoBean
    private AppRecoveryRunner appRecoveryRunner;

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .version(HttpClient.Version.HTTP_1_1)
            .build();
    private final List<String> createdAppIds = new ArrayList<>();
    private final List<String> createdRoomIds = new ArrayList<>();

    private String suffix;
    private String usernameA;
    private String usernameB;
    private String userAId;
    private String userBId;
    private String tokenA;
    private String tokenB;

    private String appId;
    private String v0Id;
    private String v0TreeHash;
    private Integer v0FileCount;
    private String builderAgentId;
    private int previewPort;
    private String chatRoomId;

    // ==================================================================
    // lifecycle
    // ==================================================================

    @BeforeAll
    void prepareUsers() {
        suffix = Long.toString(System.nanoTime(), 36);
        usernameA = "itbt_a_" + suffix;
        usernameB = "itbt_b_" + suffix;
        userAId = "itbt-a-" + suffix;
        userBId = "itbt-b-" + suffix;
        jdbc.update("INSERT INTO t_user (id, username, password, role, deleted) VALUES (?, ?, ?, ?, 0)",
                userAId, usernameA, PASSWORD, "user");
        jdbc.update("INSERT INTO t_user (id, username, password, role, deleted) VALUES (?, ?, ?, ?, 0)",
                userBId, usernameB, PASSWORD, "user");
        // user A has one enabled (default) model; it points at an unreachable local endpoint so
        // any run that reaches the model boundary fails fast instead of calling a real provider.
        jdbc.update("INSERT INTO t_model_config (id, user_id, name, provider, api_key, endpoint_url, model_name, enabled, deleted) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, 1, 0)",
                "itbt-model-" + suffix, userAId, "IT Mock Model", "openai",
                "sk-it-test-not-a-real-key-000000", "http://127.0.0.1:1/v1", "it-mock-model");
        tokenA = login(usernameA, PASSWORD);
        tokenB = login(usernameB, PASSWORD);
        assertThat(tokenA).isNotBlank();
        assertThat(tokenB).isNotBlank();
    }

    @AfterAll
    void cleanUp() {
        UserContext.clear();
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
        for (String id : createdAppIds) {
            runProcess(20, "docker", "rm", "-f", "hh-app-" + id);
            runProcess(20, "docker", "volume", "rm", "-f", "hh-app-" + id + "-modules");
        }
        try {
            jdbc.update("DELETE FROM t_app_run_event WHERE app_id IN "
                    + "(SELECT id FROM t_chat_room WHERE owner_id IN (?, ?)) OR run_id IN "
                    + "(SELECT r.id FROM t_app_run r JOIN t_chat_room c ON r.room_id = c.id WHERE c.owner_id IN (?, ?))",
                    userAId, userBId, userAId, userBId);
            jdbc.update("DELETE FROM t_app_run WHERE room_id IN (SELECT id FROM t_chat_room WHERE owner_id IN (?, ?))",
                    userAId, userBId);
            jdbc.update("DELETE FROM t_app_version WHERE room_id IN (SELECT id FROM t_chat_room WHERE owner_id IN (?, ?))",
                    userAId, userBId);
            jdbc.update("DELETE FROM t_app_preview WHERE room_id IN (SELECT id FROM t_chat_room WHERE owner_id IN (?, ?))",
                    userAId, userBId);
            jdbc.update("DELETE FROM t_app_template WHERE user_id IN (?, ?)", userAId, userBId);
            jdbc.update("DELETE FROM t_chat_message WHERE room_id IN (SELECT id FROM t_chat_room WHERE owner_id IN (?, ?))",
                    userAId, userBId);
            jdbc.update("DELETE FROM t_app_conversation WHERE room_id IN (SELECT id FROM t_chat_room WHERE owner_id IN (?, ?))",
                    userAId, userBId);
            jdbc.update("DELETE FROM t_chat_room WHERE owner_id IN (?, ?)", userAId, userBId);
            jdbc.update("DELETE FROM t_agent WHERE user_id IN (?, ?)", userAId, userBId);
            jdbc.update("DELETE FROM t_model_config WHERE user_id IN (?, ?)", userAId, userBId);
            jdbc.update("DELETE FROM t_user WHERE id IN (?, ?)", userAId, userBId);
        } catch (RuntimeException ex) {
            System.err.println("[AppStudioIntegrationTest] DB cleanup issue: " + ex.getMessage());
        }
        deleteRecursivelyWithRetry(workspaceProperties.basePath().resolve(userAId));
        deleteRecursivelyWithRetry(workspaceProperties.basePath().resolve(userBId));
        deleteRecursivelyWithRetry(appProperties.snapshotRoot(workspaceProperties.basePath()).resolve(userAId));
        deleteRecursivelyWithRetry(appProperties.snapshotRoot(workspaceProperties.basePath()).resolve(userBId));
        deleteRecursivelyWithRetry(workspaceProperties.basePath().resolve("_app_templates").resolve(userAId));
        deleteRecursivelyWithRetry(workspaceProperties.basePath().resolve("_app_templates").resolve(userBId));
    }

    // ==================================================================
    // 1. real create: room + v0 snapshot + builder agent + preview row + starter
    // ==================================================================

    @Test
    @Order(1)
    void createAppPersistsRoomInitialVersionBuilderAgentStarterSnapshotAndPreviewRow() throws Exception {
        UserContext.set(loginUser(userAId, usernameA));
        CreateAppRequest request = new CreateAppRequest();
        request.setName("集成测试待办");

        CreateAppVO created = appService.createApp(request);

        assertThat(created).isNotNull();
        appId = created.getAppId();
        createdAppIds.add(appId);
        assertThat(appId).isNotBlank();
        assertThat(created.getName()).isEqualTo("集成测试待办");
        assertThat(created.getTemplate()).isEqualTo("vite-react-ts");
        assertThat(created.getVersionId()).isNotBlank();
        assertThat(created.getVersionNo()).isZero();
        assertThat(created.getRunId()).as("name-only creation must not submit a run").isNull();
        assertThat(created.getPreview()).isNotNull();
        assertThat(created.getPreview().getActiveVersionId()).isEqualTo(created.getVersionId());
        v0Id = created.getVersionId();

        // --- room row: APP room with template + active version pointer ---
        Map<String, Object> room = one("SELECT id, owner_id, title, room_type, app_template, active_version_id, "
                + "current_conversation_id, deleted FROM t_chat_room WHERE id = ?", appId);
        assertThat(room.get("owner_id")).isEqualTo(userAId);
        assertThat(room.get("title")).isEqualTo("集成测试待办");
        assertThat(room.get("room_type")).isEqualTo(AppConstants.ROOM_TYPE_APP);
        assertThat(room.get("app_template")).isEqualTo("vite-react-ts");
        assertThat(room.get("active_version_id")).isEqualTo(v0Id);
        assertThat(room.get("current_conversation_id"))
                .as("new room points at its default build conversation (appId)")
                .isEqualTo(appId);
        assertThat(number(room, "deleted")).isZero();

        // --- t_app_conversation: default conversation row created with the room ---
        Map<String, Object> defaultConversation = one(
                "SELECT id, room_id, user_id, seq_no FROM t_app_conversation WHERE room_id = ?", appId);
        assertThat(defaultConversation.get("id")).isEqualTo(appId);
        assertThat(defaultConversation.get("room_id")).isEqualTo(appId);
        assertThat(defaultConversation.get("user_id")).isEqualTo(userAId);
        assertThat(number(defaultConversation, "seq_no")).isZero();
        assertThat(count("SELECT count(*) FROM t_app_conversation WHERE room_id = ?", appId)).isEqualTo(1);

        // --- t_app_version: immutable v0 snapshot of the starter ---
        Map<String, Object> versionRow = one("SELECT id, version_no, parent_version_id, run_id, summary, snapshot_path, "
                + "tree_hash, file_count, size_bytes FROM t_app_version WHERE room_id = ?", appId);
        assertThat(versionRow.get("id")).isEqualTo(v0Id);
        assertThat(number(versionRow, "version_no")).isZero();
        assertThat(versionRow.get("parent_version_id")).isNull();
        assertThat(versionRow.get("run_id")).isNull();
        assertThat(versionRow.get("summary")).isEqualTo("初始模板：vite-react-ts");
        assertThat(versionRow.get("snapshot_path")).isEqualTo(userAId + "/" + appId + "/v0.tar.gz");
        v0TreeHash = (String) versionRow.get("tree_hash");
        assertThat(v0TreeHash).matches("[0-9a-f]{64}");
        v0FileCount = number(versionRow, "file_count");
        assertThat(v0FileCount).isGreaterThanOrEqualTo(8);
        assertThat(((Number) versionRow.get("size_bytes")).longValue()).isPositive();

        // --- t_agent: one hidden APP_BUILDER row with built-in prompt and empty model binding ---
        List<Map<String, Object>> agents = jdbc.queryForList(
                "SELECT id, user_id, name, agent_type, model_config_id, sys_prompt, deleted FROM t_agent "
                        + "WHERE user_id = ? AND deleted = 0", userAId);
        assertThat(agents).hasSize(1);
        Map<String, Object> agentRow = agents.get(0);
        builderAgentId = (String) agentRow.get("id");
        assertThat(builderAgentId).isNotBlank();
        assertThat(agentRow.get("agent_type")).isEqualTo(AppConstants.AGENT_TYPE_APP_BUILDER);
        assertThat(agentRow.get("name")).isEqualTo(AppConstants.BUILDER_AGENT_NAME);
        assertThat(agentRow.get("model_config_id")).isEqualTo("");
        assertThat((String) agentRow.get("sys_prompt")).isNotBlank().isEqualTo(builderAgentService.builderPrompt());
        assertThat(number(agentRow, "deleted")).isZero();

        // --- t_app_preview: fixed host port + stable preview URL + container name ---
        Map<String, Object> previewRow = one("SELECT provider, host_port, preview_url, container_name, status "
                + "FROM t_app_preview WHERE room_id = ?", appId);
        previewPort = number(previewRow, "host_port");
        assertThat(previewPort).isBetween(appProperties.getPreviewPortMin(), appProperties.getPreviewPortMax());
        assertThat(previewRow.get("preview_url")).isEqualTo("http://127.0.0.1:" + previewPort);
        assertThat(previewRow.get("container_name")).isEqualTo("hh-app-" + appId);
        assertThat(previewRow.get("provider")).isEqualTo("docker");
        assertThat((String) previewRow.get("status"))
                .isIn(AppConstants.PREVIEW_STATUS_RUNNING, AppConstants.PREVIEW_STATUS_ERROR,
                        AppConstants.PREVIEW_STATUS_STARTING, AppConstants.PREVIEW_STATUS_STOPPED);
        assertThat(created.getPreview().getPort()).isEqualTo(previewPort);

        assertThat(count("SELECT count(*) FROM t_app_run WHERE room_id = ?", appId)).isZero();
        // name-only creation writes the builder greeting into the default conversation
        assertThat(count("SELECT count(*) FROM t_chat_message WHERE room_id = ?", appId)).isEqualTo(1);
        Map<String, Object> greetingRow = one(
                "SELECT sender_type, content, conversation_id FROM t_chat_message WHERE room_id = ?", appId);
        assertThat(greetingRow.get("sender_type")).isEqualTo(AppConstants.SENDER_AGENT);
        assertThat(greetingRow.get("content")).isEqualTo(AppConstants.GREETING_MESSAGE);
        assertThat(greetingRow.get("conversation_id")).isEqualTo(appId);

        // --- workspace starter copy: output contains the template, never node_modules ---
        Path appRoot = workspaceProperties.roomPath(userAId, appId).resolve("output");
        assertThat(appRoot).isDirectory();
        assertThat(appRoot.resolve("index.html")).isRegularFile();
        assertThat(appRoot.resolve("package.json")).isRegularFile();
        assertThat(appRoot.resolve("package-lock.json")).isRegularFile();
        assertThat(appRoot.resolve("vite.config.ts")).isRegularFile();
        assertThat(appRoot.resolve("tsconfig.json")).isRegularFile();
        assertThat(appRoot.resolve("src/App.tsx")).isRegularFile();
        assertThat(appRoot.resolve("src/main.tsx")).isRegularFile();
        assertThat(appRoot.resolve("src/index.css")).isRegularFile();
        assertThat(appRoot.resolve(".gitignore")).as(".gitignore is part of the starter but not copied").doesNotExist();
        // Docker creates an empty mount-point directory for the named node_modules volume when
        // the runtime container starts; installed dependencies must never be written to host output.
        assertNoInstalledModulesOnHost(appRoot);
        assertThat(appRoot.resolve("dist")).doesNotExist();
        assertThat(Files.readString(appRoot.resolve("index.html"))).contains("id=\"root\"");

        // --- snapshot tar.gz exists and round-trips without internal directories ---
        Path snapshotFile = versionService.snapshotRoot().resolve(userAId).resolve(appId).resolve("v0.tar.gz");
        assertThat(snapshotFile).isRegularFile();
        assertThat(Files.size(snapshotFile)).isPositive();
        Path restoreDir = Files.createTempDirectory("hh-it-restore-");
        try {
            TreeStats restored = snapshotSupport.restoreSnapshot(snapshotFile, v0TreeHash, restoreDir);
            assertThat(restored.treeHash()).isEqualTo(v0TreeHash);
            assertThat(restored.fileCount()).isEqualTo(v0FileCount);
            assertThat(restoreDir.resolve("index.html")).isRegularFile();
            assertThat(restoreDir.resolve("package.json")).isRegularFile();
            assertThat(restoreDir.resolve("src/App.tsx")).isRegularFile();
            assertThat(restoreDir.resolve("src/main.tsx")).isRegularFile();
            assertThat(restoreDir.resolve("node_modules")).doesNotExist();
            assertThat(restoreDir.resolve("dist")).doesNotExist();
            assertThat(restoreDir.resolve(".git")).doesNotExist();
            assertThat(restoreDir.resolve("coverage")).doesNotExist();
            assertThat(restoreDir.resolve(".vite")).doesNotExist();
            assertThat(restoreDir.resolve(".gitignore")).doesNotExist();
        } finally {
            deleteRecursively(restoreDir);
        }
        assertThat(snapshotSupport.computeTreeStats(appRoot).treeHash())
                .as("application root matches the v0 snapshot right after creation")
                .isEqualTo(v0TreeHash);

        // --- detail / list / messages / versions / files service views ---
        AppDetailVO detail = appService.getAppDetail(appId);
        assertThat(detail.getId()).isEqualTo(appId);
        assertThat(detail.getName()).isEqualTo("集成测试待办");
        assertThat(detail.getTemplate()).isEqualTo("vite-react-ts");
        assertThat(detail.getActiveVersionId()).isEqualTo(v0Id);
        assertThat(detail.getActiveVersionNo()).isZero();
        assertThat(detail.getCurrentConversationId()).isEqualTo(appId);
        assertThat(detail.isDefaultModelReady()).isTrue();
        assertThat(detail.getCurrentRun()).isNull();
        assertThat(detail.getLatestRun()).isNull();
        assertThat(detail.getPreview()).isNotNull();
        assertThat(detail.getPreview().getPort()).isEqualTo(previewPort);
        assertThat(detail.getPreview().getUrl()).isEqualTo("http://127.0.0.1:" + previewPort);
        assertThat(detail.getPreview().getActiveVersionId()).isEqualTo(v0Id);

        List<AppSummaryVO> apps = appService.listApps();
        assertThat(apps).extracting(AppSummaryVO::getId).containsExactly(appId);
        AppSummaryVO summary = apps.get(0);
        assertThat(summary.getName()).isEqualTo("集成测试待办");
        assertThat(summary.getTemplate()).isEqualTo("vite-react-ts");
        assertThat(summary.getActiveVersionId()).isEqualTo(v0Id);
        assertThat(summary.getActiveVersionNo()).isZero();
        assertThat(summary.getPreviewStatus()).isEqualTo(previewRow.get("status"));
        assertThat(summary.getPreviewUrl()).isEqualTo("http://127.0.0.1:" + previewPort);
        assertThat(summary.getLatestRunStatus()).isNull();

        List<ChatMessageVO> messages = appService.listMessages(appId);
        assertThat(messages).singleElement().satisfies(vo -> {
            assertThat(vo.getSenderType()).isEqualTo(AppConstants.SENDER_AGENT);
            assertThat(vo.getContent()).isEqualTo(AppConstants.GREETING_MESSAGE);
            assertThat(vo.getConversationId()).isEqualTo(appId);
        });

        List<AppVersionVO> versions = versionService.listVersions(appService.requireOwnedApp(appId));
        assertThat(versions).singleElement().satisfies(vo -> {
            assertThat(vo.getId()).isEqualTo(v0Id);
            assertThat(vo.getVersionNo()).isZero();
            assertThat(vo.getSummary()).isEqualTo("初始模板：vite-react-ts");
            assertThat(vo.getParentVersionId()).isNull();
            assertThat(vo.getRunId()).isNull();
            assertThat(vo.getTreeHash()).isEqualTo(v0TreeHash);
            assertThat(vo.getFileCount()).isEqualTo(v0FileCount);
            assertThat(vo.getSizeBytes()).isPositive();
            assertThat(vo.isActive()).isTrue();
            assertThat(vo.getCreateTime()).isNotNull();
        });

        List<WorkspaceFileVO> files = workspaceService.listAppFiles(userAId, appId);
        assertThat(files).extracting(WorkspaceFileVO::getName)
                .contains("src", "index.html", "package.json")
                .doesNotContain("node_modules", "dist", ".vite", ".git");
        WorkspaceFileVO src = files.stream().filter(node -> node.getName().equals("src")).findFirst().orElseThrow();
        assertThat(src.isDirectory()).isTrue();
        assertThat(src.getChildren()).extracting(WorkspaceFileVO::getPath)
                .contains("src/App.tsx", "src/main.tsx");
    }

    // ==================================================================
    // 2. no default model over HTTP leaves no dirty data
    // ==================================================================

    @Test
    @Order(2)
    void createAppWithoutDefaultModelOverHttpReturnsA020003AndWritesNothing() {
        HttpResult result = post("/apps", tokenB, "{\"name\":\"无模型应用\",\"prompt\":\"做一个应用\"}");

        assertThat(result.status()).isEqualTo(200);
        JsonNode body = json(result);
        assertThat(body.path("code").asText()).isEqualTo(AppErrorCode.APP_DEFAULT_MODEL_MISSING.code());
        assertThat(body.path("message").asText()).contains("默认模型");
        assertThat(body.path("data").isNull() || body.path("data").isMissingNode()).isTrue();

        // no room, version, agent, preview, run or workspace was created for user B
        assertThat(count("SELECT count(*) FROM t_chat_room WHERE owner_id = ?", userBId)).isZero();
        assertThat(count("SELECT count(*) FROM t_agent WHERE user_id = ?", userBId)).isZero();
        assertThat(count("SELECT count(*) FROM t_app_run r JOIN t_chat_room c ON r.room_id = c.id WHERE c.owner_id = ?", userBId)).isZero();
        assertThat(count("SELECT count(*) FROM t_app_version v JOIN t_chat_room c ON v.room_id = c.id WHERE c.owner_id = ?", userBId)).isZero();
        assertThat(count("SELECT count(*) FROM t_app_preview p JOIN t_chat_room c ON p.room_id = c.id WHERE c.owner_id = ?", userBId)).isZero();
        assertThat(workspaceProperties.basePath().resolve(userBId)).doesNotExist();
        assertThat(appProperties.snapshotRoot(workspaceProperties.basePath()).resolve(userBId)).doesNotExist();
    }

    // ==================================================================
    // 3. ownership isolation (service + HTTP)
    // ==================================================================

    @Test
    @Order(3)
    void appOwnershipIsolationRejectsSecondUserEverywhere() {
        Assumptions.assumeTrue(appId != null, "prerequisite create test did not run");

        UserContext.set(loginUser(userBId, usernameB));
        assertThatThrownBy(() -> appService.getAppDetail(appId))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020004"));
        assertThatThrownBy(() -> appService.listMessages(appId))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020004"));
        assertThatThrownBy(() -> appService.ensurePreview(appId))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020004"));
        assertThatThrownBy(() -> appService.activateVersion(appId, v0Id))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020004"));
        assertThatThrownBy(() -> runCoordinator.listRuns(appId, 20))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020004"));
        assertThatThrownBy(() -> runCoordinator.submitRun(appId, runRequest("越权构建")))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020004"));
        assertThat(appService.listApps()).isEmpty();

        // --- HTTP: user B cannot read/write app A through any endpoint ---
        String[] forbiddenGets = {
                "/apps/" + appId,
                "/apps/" + appId + "/messages",
                "/apps/" + appId + "/conversations",
                "/apps/" + appId + "/versions",
                "/apps/" + appId + "/files",
                "/apps/" + appId + "/file?path=src%2FApp.tsx",
                "/apps/" + appId + "/runs",
                "/apps/" + appId + "/runs/any-run/events/replay",
                "/apps/" + appId + "/preview"
        };
        for (String path : forbiddenGets) {
            assertForbidden(get(path, tokenB), path);
        }
        assertForbidden(post("/apps/" + appId + "/runs", tokenB, "{\"prompt\":\"越权构建\"}"), "POST runs");
        assertForbidden(post("/apps/" + appId + "/versions/" + v0Id + "/activate", tokenB, null), "POST activate");
        assertForbidden(post("/apps/" + appId + "/conversations", tokenB, null), "POST conversations");
        assertForbidden(post("/apps/" + appId + "/conversations/" + appId + "/activate", tokenB, null),
                "POST activate conversation");
        assertForbidden(post("/apps/" + appId + "/notes", tokenB, "{\"path\":\"src/App.tsx\",\"note\":\"x\"}"), "POST notes");
        assertThat(count("SELECT count(*) FROM t_app_run WHERE room_id = ?", appId)).isZero();
        // only the creation greeting exists: user B read/wrote nothing
        assertThat(count("SELECT count(*) FROM t_chat_message WHERE room_id = ?", appId)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM t_app_conversation WHERE room_id = ?", appId)).isEqualTo(1);
        assertThat(one("SELECT active_version_id FROM t_chat_room WHERE id = ?", appId).get("active_version_id"))
                .isEqualTo(v0Id);
        assertThat(one("SELECT current_conversation_id FROM t_chat_room WHERE id = ?", appId)
                .get("current_conversation_id")).isEqualTo(appId);

        // --- HTTP: user B's own app list is empty; user A still sees exactly app A ---
        JsonNode listB = json(get("/apps", tokenB));
        assertThat(listB.path("code").asText()).isEqualTo("0");
        assertThat(listB.path("data")).isEmpty();

        JsonNode detailA = json(get("/apps/" + appId, tokenA));
        assertThat(detailA.path("code").asText()).isEqualTo("0");
        JsonNode data = detailA.path("data");
        assertThat(data.path("id").asText()).isEqualTo(appId);
        assertThat(data.path("name").asText()).isEqualTo("集成测试待办");
        assertThat(data.path("activeVersionId").asText()).isEqualTo(v0Id);
        assertThat(data.path("activeVersionNo").asInt()).isZero();
        assertThat(data.path("currentConversationId").asText()).isEqualTo(appId);
        assertThat(data.path("defaultModelReady").asBoolean()).isTrue();
        assertThat(data.path("currentRun").isNull()).isTrue();
        assertThat(data.path("latestRun").isNull()).isTrue();
        assertThat(data.path("preview").path("port").asInt()).isEqualTo(previewPort);
        assertThat(data.path("preview").path("activeVersionId").asText()).isEqualTo(v0Id);

        JsonNode listA = json(get("/apps", tokenA));
        assertThat(listA.path("code").asText()).isEqualTo("0");
        assertThat(listA.path("data")).hasSize(1);
        assertThat(listA.path("data").get(0).path("id").asText()).isEqualTo(appId);
        assertThat(listA.path("data").get(0).path("activeVersionNo").asInt()).isZero();
    }

    // ==================================================================
    // 4. chat/agent domain isolation with real mixed rooms
    // ==================================================================

    @Test
    @Order(4)
    void legacyChatAndAgentApisStayIsolatedFromAppsAndTheBuilderAgent() {
        Assumptions.assumeTrue(appId != null, "prerequisite create test did not run");
        UserContext.set(loginUser(userAId, usernameA));

        // a real legacy CHAT room for the same user -> mixed data in t_chat_room
        ChatRoomCreateRequest chatRequest = new ChatRoomCreateRequest();
        chatRequest.setTitle("集成测试旧聊天室");
        chatRequest.setAgentIds(List.of());
        chatRoomId = chatRoomService.create(chatRequest);
        createdRoomIds.add(chatRoomId);
        assertThat(chatRoomId).isNotBlank();
        Map<String, Object> chatRow = one("SELECT room_type, app_template, active_version_id FROM t_chat_room WHERE id = ?", chatRoomId);
        assertThat(chatRow.get("room_type")).isEqualTo(AppConstants.ROOM_TYPE_CHAT);
        assertThat(chatRow.get("app_template")).isNull();
        assertThat(chatRow.get("active_version_id")).isNull();

        // room lists are separated at query level: apps only see APP rooms, chat only CHAT rooms
        assertThat(appService.listApps()).extracting(AppSummaryVO::getId).containsExactly(appId);
        assertThat(chatRoomService.listRooms()).extracting(ChatRoomVO::getId).containsExactly(chatRoomId);
        assertThat(chatRoomService.listMessages(chatRoomId)).isEmpty();

        // legacy chat endpoints reject the APP room with an explicit message
        assertThatThrownBy(() -> chatRoomService.listMessages(appId))
                .isInstanceOf(ClientException.class)
                .hasMessage("应用房间不支持聊天室接口，请使用应用工坊接口");
        ChatSendRequest send = new ChatSendRequest();
        send.setContent("hello");
        assertThatThrownBy(() -> chatRoomService.send(appId, send))
                .isInstanceOf(ClientException.class)
                .hasMessage("应用房间不支持聊天室接口，请使用应用工坊接口");
        assertThatThrownBy(() -> chatRoomService.updateAgents(appId, new com.hh.ai.chat.controller.request.ChatRoomAgentsRequest()))
                .isInstanceOf(ClientException.class)
                .hasMessage("应用房间不支持聊天室接口，请使用应用工坊接口");
        assertThatThrownBy(() -> chatRoomService.deleteRoom(appId))
                .isInstanceOf(ClientException.class)
                .hasMessage("应用房间不支持聊天室接口，请使用应用工坊接口");

        // AI employee APIs hide and protect the system builder agent
        assertThat(agentService.listByUser()).isEmpty();
        assertThatThrownBy(() -> agentService.getOwned(builderAgentId))
                .isInstanceOf(ClientException.class)
                .hasMessage("系统内置应用构建 Agent 不可编辑或删除");
        AgentUpdateRequest tamper = new AgentUpdateRequest();
        tamper.setName("hacked");
        assertThatThrownBy(() -> agentService.update(builderAgentId, tamper))
                .isInstanceOf(ClientException.class)
                .hasMessage("系统内置应用构建 Agent 不可编辑或删除");
        assertThatThrownBy(() -> agentService.delete(builderAgentId))
                .isInstanceOf(ClientException.class)
                .hasMessage("系统内置应用构建 Agent 不可编辑或删除");

        // --- over real HTTP ---
        JsonNode chatRooms = json(get("/chat-rooms", tokenA));
        assertThat(chatRooms.path("code").asText()).isEqualTo("0");
        assertThat(chatRooms.path("data")).hasSize(1);
        assertThat(chatRooms.path("data").get(0).path("id").asText()).isEqualTo(chatRoomId);
        assertThat(chatRooms.path("data").get(0).path("title").asText()).isEqualTo("集成测试旧聊天室");

        JsonNode chatMessages = json(get("/chat-rooms/" + appId + "/messages", tokenA));
        assertThat(chatMessages.path("code").asText()).isNotEqualTo("0");
        assertThat(chatMessages.path("message").asText()).isEqualTo("应用房间不支持聊天室接口，请使用应用工坊接口");
        JsonNode chatSend = json(post("/chat-rooms/" + appId + "/messages", tokenA, "{\"content\":\"hi\"}"));
        assertThat(chatSend.path("code").asText()).isNotEqualTo("0");
        assertThat(chatSend.path("message").asText()).isEqualTo("应用房间不支持聊天室接口，请使用应用工坊接口");

        JsonNode agents = json(get("/agents", tokenA));
        assertThat(agents.path("code").asText()).isEqualTo("0");
        assertThat(agents.path("data")).isEmpty();

        JsonNode agentDelete = json(delete("/agents/" + builderAgentId, tokenA));
        assertThat(agentDelete.path("code").asText()).isNotEqualTo("0");
        assertThat(agentDelete.path("message").asText()).isEqualTo("系统内置应用构建 Agent 不可编辑或删除");
        JsonNode agentUpdate = json(put("/agents/" + builderAgentId, tokenA, "{\"name\":\"hacked\"}"));
        assertThat(agentUpdate.path("code").asText()).isNotEqualTo("0");
        assertThat(agentUpdate.path("message").asText()).isEqualTo("系统内置应用构建 Agent 不可编辑或删除");

        // the app list over HTTP never leaks the CHAT room, and the builder row is intact
        JsonNode apps = json(get("/apps", tokenA));
        assertThat(apps.path("data")).hasSize(1);
        assertThat(apps.path("data").get(0).path("id").asText()).isEqualTo(appId);
        Map<String, Object> builderRow = one("SELECT name, sys_prompt FROM t_agent WHERE id = ?", builderAgentId);
        assertThat(builderRow.get("name")).isEqualTo(AppConstants.BUILDER_AGENT_NAME);
        assertThat(builderRow.get("sys_prompt")).isEqualTo(builderAgentService.builderPrompt());
        // legacy chat calls never touched the app room's greeting message
        assertThat(count("SELECT count(*) FROM t_chat_message WHERE room_id = ?", appId)).isEqualTo(1);
    }

    // ==================================================================
    // 5. HTTP file tree / text / download / notes / version list
    // ==================================================================

    @Test
    @Order(5)
    void fileAndVersionHttpEndpointsServeOnlyTheApplicationRoot() throws Exception {
        Assumptions.assumeTrue(appId != null, "prerequisite create test did not run");
        Path appRoot = workspaceProperties.roomPath(userAId, appId).resolve("output");
        Path roomDir = workspaceProperties.roomPath(userAId, appId);
        Files.createDirectories(appRoot.resolve("node_modules/fake"));
        Files.writeString(appRoot.resolve("node_modules/fake/index.js"), "module.exports = {};");
        Files.createDirectories(appRoot.resolve("dist"));
        Files.writeString(appRoot.resolve("dist/leftover.js"), "built");
        Files.createDirectories(appRoot.resolve(".vite"));
        Files.writeString(appRoot.resolve(".vite/deps.js"), "deps");
        Files.writeString(roomDir.resolve("outside.txt"), "room-level secret");

        // tree hides internal directories and room-level files
        JsonNode files = json(get("/apps/" + appId + "/files", tokenA));
        assertThat(files.path("code").asText()).isEqualTo("0");
        assertThat(files.path("data")).hasSizeGreaterThanOrEqualTo(3);
        List<String> topNames = new ArrayList<>();
        files.path("data").forEach(node -> topNames.add(node.path("name").asText()));
        assertThat(topNames).contains("src", "index.html", "package.json")
                .doesNotContain("node_modules", "dist", ".vite", "outside.txt", ".app-notes.json");
        JsonNode srcNode = null;
        for (JsonNode node : files.path("data")) {
            if ("src".equals(node.path("name").asText())) {
                srcNode = node;
            }
        }
        assertThat(srcNode).isNotNull();
        List<String> srcChildren = new ArrayList<>();
        srcNode.path("children").forEach(node -> srcChildren.add(node.path("path").asText()));
        assertThat(srcChildren).contains("src/App.tsx", "src/main.tsx");

        // text read: allowed inside output
        JsonNode text = json(get("/apps/" + appId + "/file?path=" + encode("src/App.tsx"), tokenA));
        assertThat(text.path("code").asText()).isEqualTo("0");
        assertThat(text.path("data").asText()).isEqualTo(Files.readString(appRoot.resolve("src/App.tsx")));

        // path traversal / absolute / Windows drive / room-level targets are rejected
        assertFileRejected(get("/apps/" + appId + "/file?path=" + encode("../outside.txt"), tokenA),
                "Invalid application file path");
        assertFileRejected(get("/apps/" + appId + "/file?path=" + encode("src/../../outside.txt"), tokenA),
                "Invalid application file path");
        assertFileRejected(get("/apps/" + appId + "/file?path=" + encode("C:\\Windows\\win.ini"), tokenA),
                "Invalid application file path");
        assertFileRejected(get("/apps/" + appId + "/file?path=" + encode("/etc/passwd"), tokenA),
                "Invalid application file path");

        // internal directories are hidden from the tree AND rejected even when they exist on disk
        assertFileRejected(get("/apps/" + appId + "/file?path=" + encode("node_modules/fake/index.js"), tokenA),
                "Application file is not accessible");
        assertFileRejected(get("/apps/" + appId + "/file?path=" + encode("dist/leftover.js"), tokenA),
                "Application file is not accessible");
        assertFileRejected(get("/apps/" + appId + "/file?path=" + encode(".vite/deps.js"), tokenA),
                "Application file is not accessible");

        // bytes download of a regular file (no Result envelope)
        HttpResult download = get("/apps/" + appId + "/download?path=index.html", tokenA);
        assertThat(download.status()).isEqualTo(200);
        assertThat(download.body()).contains("<!doctype html>").contains("id=\"root\"");

        // notes live at room level (outside output) and surface on the file tree node
        HttpResult note = post("/apps/" + appId + "/notes", tokenA,
                "{\"path\":\"src/App.tsx\",\"note\":\"HTTP 备注\"}");
        assertThat(note.status()).isEqualTo(200);
        assertThat(json(note).path("code").asText()).isEqualTo("0");
        assertThat(roomDir.resolve(".app-notes.json")).isRegularFile();
        assertThat(appRoot.resolve(".app-notes.json")).doesNotExist();
        assertThat(Files.readString(roomDir.resolve(".app-notes.json"))).contains("src/App.tsx").contains("HTTP 备注");
        JsonNode afterNote = json(get("/apps/" + appId + "/files", tokenA));
        String noteValue = null;
        for (JsonNode node : afterNote.path("data")) {
            if ("src".equals(node.path("name").asText())) {
                for (JsonNode child : node.path("children")) {
                    if ("src/App.tsx".equals(child.path("path").asText())) {
                        noteValue = child.path("note").asText(null);
                    }
                }
            }
        }
        assertThat(noteValue).isEqualTo("HTTP 备注");
        List<String> namesAfterNote = new ArrayList<>();
        afterNote.path("data").forEach(node -> namesAfterNote.add(node.path("name").asText()));
        assertThat(namesAfterNote).doesNotContain(".app-notes.json");

        // version list + greeting-only messages/runs over HTTP
        JsonNode versions = json(get("/apps/" + appId + "/versions", tokenA));
        assertThat(versions.path("code").asText()).isEqualTo("0");
        assertThat(versions.path("data")).hasSize(1);
        assertThat(versions.path("data").get(0).path("id").asText()).isEqualTo(v0Id);
        assertThat(versions.path("data").get(0).path("versionNo").asInt()).isZero();
        assertThat(versions.path("data").get(0).path("active").asBoolean()).isTrue();
        assertThat(versions.path("data").get(0).path("treeHash").asText()).isEqualTo(v0TreeHash);

        JsonNode messages = json(get("/apps/" + appId + "/messages", tokenA));
        assertThat(messages.path("code").asText()).isEqualTo("0");
        assertThat(messages.path("data")).hasSize(1);
        assertThat(messages.path("data").get(0).path("senderType").asText()).isEqualTo(AppConstants.SENDER_AGENT);
        assertThat(messages.path("data").get(0).path("content").asText()).isEqualTo(AppConstants.GREETING_MESSAGE);
        assertThat(messages.path("data").get(0).path("conversationId").asText()).isEqualTo(appId);
        JsonNode runs = json(get("/apps/" + appId + "/runs", tokenA));
        assertThat(runs.path("data")).isEmpty();

        // --- build conversations over HTTP: list -> create -> message isolation -> switch back ---
        JsonNode conversations = json(get("/apps/" + appId + "/conversations", tokenA));
        assertThat(conversations.path("code").asText()).isEqualTo("0");
        assertThat(conversations.path("data")).hasSize(1);
        JsonNode initialConversation = conversations.path("data").get(0);
        assertThat(initialConversation.path("id").asText()).isEqualTo(appId);
        assertThat(initialConversation.path("seqNo").asInt()).isZero();
        assertThat(initialConversation.path("current").asBoolean()).isTrue();
        assertThat(initialConversation.path("messageCount").asInt()).isEqualTo(1);
        assertThat(initialConversation.path("title").asText()).isEqualTo("初始会话");

        JsonNode createdConversations = json(post("/apps/" + appId + "/conversations", tokenA, null));
        assertThat(createdConversations.path("code").asText()).isEqualTo("0");
        assertThat(createdConversations.path("data")).hasSize(2);
        assertThat(createdConversations.path("data").get(0).path("id").asText()).isEqualTo(appId);
        assertThat(createdConversations.path("data").get(0).path("current").asBoolean()).isFalse();
        JsonNode createdConversation = createdConversations.path("data").get(1);
        assertThat(createdConversation.path("id").asText()).isEqualTo(appId + "-c1");
        assertThat(createdConversation.path("seqNo").asInt()).isEqualTo(1);
        assertThat(createdConversation.path("current").asBoolean()).isTrue();
        assertThat(createdConversation.path("title").asText()).isEqualTo("新会话 1");
        assertThat(createdConversation.path("messageCount").asInt()).isZero();
        assertThat(one("SELECT current_conversation_id FROM t_chat_room WHERE id = ?", appId)
                .get("current_conversation_id")).isEqualTo(appId + "-c1");
        assertThat(count("SELECT count(*) FROM t_app_conversation WHERE room_id = ?", appId)).isEqualTo(2);

        // the new conversation starts with an empty message panel; its messages stay isolated
        JsonNode newMessages = json(get("/apps/" + appId + "/messages", tokenA));
        assertThat(newMessages.path("data")).isEmpty();
        String newConversationMessageId = "itbt-msg-c1-" + suffix;
        jdbc.update("INSERT INTO t_chat_message (id, room_id, sender_type, sender_id, content, conversation_id, create_time) "
                        + "VALUES (?, ?, 'USER', ?, ?, ?, CURRENT_TIMESTAMP)",
                newConversationMessageId, appId, userAId, "新会话里的需求", appId + "-c1");
        JsonNode c1Messages = json(get("/apps/" + appId + "/messages", tokenA));
        assertThat(c1Messages.path("data")).hasSize(1);
        assertThat(c1Messages.path("data").get(0).path("content").asText()).isEqualTo("新会话里的需求");
        assertThat(c1Messages.path("data").get(0).path("conversationId").asText()).isEqualTo(appId + "-c1");
        JsonNode afterC1Message = json(get("/apps/" + appId + "/conversations", tokenA));
        assertThat(afterC1Message.path("data").get(1).path("title").asText()).isEqualTo("新会话里的需求");
        assertThat(afterC1Message.path("data").get(1).path("messageCount").asInt()).isEqualTo(1);

        // switching back to the default conversation restores only its own history
        JsonNode activated = json(post("/apps/" + appId + "/conversations/" + appId + "/activate", tokenA, null));
        assertThat(activated.path("code").asText()).isEqualTo("0");
        assertThat(activated.path("data")).hasSize(2);
        assertThat(activated.path("data").get(0).path("current").asBoolean()).isTrue();
        assertThat(activated.path("data").get(1).path("current").asBoolean()).isFalse();
        assertThat(one("SELECT current_conversation_id FROM t_chat_room WHERE id = ?", appId)
                .get("current_conversation_id")).isEqualTo(appId);
        JsonNode messagesBack = json(get("/apps/" + appId + "/messages", tokenA));
        assertThat(messagesBack.path("data")).hasSize(1);
        assertThat(messagesBack.path("data").get(0).path("content").asText()).isEqualTo(AppConstants.GREETING_MESSAGE);
        assertThat(messagesBack.path("data").get(0).path("conversationId").asText()).isEqualTo(appId);

        // unknown conversation -> A020015
        JsonNode unknownConversation = json(post("/apps/" + appId + "/conversations/does-not-exist/activate", tokenA, null));
        assertThat(unknownConversation.path("code").asText()).isEqualTo(AppErrorCode.APP_CONVERSATION_NOT_FOUND.code());
        assertThat(unknownConversation.path("message").asText()).isEqualTo("会话不存在");

        // invalid run submission is rejected before touching the run table
        JsonNode badRun = json(post("/apps/" + appId + "/runs", tokenA, "{\"prompt\":\"   \"}"));
        assertThat(badRun.path("code").asText()).isEqualTo(AppErrorCode.APP_INVALID_REQUEST.code());
        assertThat(badRun.path("message").asText()).isEqualTo("请输入需求内容");
        assertThat(count("SELECT count(*) FROM t_app_run WHERE room_id = ?", appId)).isZero();
    }

    // ==================================================================
    // 6. event log persistence, replay endpoint and real SSE frames
    // ==================================================================

    @Test
    @Order(6)
    void runEventLogSupportsReplayEndpointAndRealSseFrames() throws Exception {
        Assumptions.assumeTrue(appId != null, "prerequisite create test did not run");
        String runId = "itbt-run-sse-" + suffix;
        jdbc.update("INSERT INTO t_app_run (id, room_id, user_id, agent_id, prompt, status, phase, base_version_id, "
                        + "result_version_id, model_config_id, model_name, create_time, start_time, end_time, updated_time) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
                runId, appId, userAId, builderAgentId, "事件回放", "SUCCEEDED", "DONE", v0Id, v0Id,
                "itbt-model-" + suffix, "it-mock-model");

        // append through the real persisted event log (real PostgreSQL seq/unique index)
        AppRunEventVO first = eventService.append(appId, runId, AppEventType.RUN_STATUS, builderAgentId,
                AppConstants.BUILDER_AGENT_NAME, payload("status", "RUNNING", "phase", "BUILDING"));
        AppRunEventVO second = eventService.append(appId, runId, AppEventType.TEXT_DELTA, builderAgentId,
                AppConstants.BUILDER_AGENT_NAME, Map.of("text", "你好，应用已生成"));
        AppRunEventVO third = eventService.append(appId, runId, AppEventType.TEXT_DELTA, builderAgentId,
                AppConstants.BUILDER_AGENT_NAME, Map.of("text", "第二段增量"));
        AppRunEventVO fourth = eventService.append(appId, runId, AppEventType.RUN_FINISHED, builderAgentId,
                AppConstants.BUILDER_AGENT_NAME, payload("status", "SUCCEEDED", "versionNo", 0));
        assertThat(List.of(first, second, third, fourth)).extracting(AppRunEventVO::getSeq).containsExactly(1, 2, 3, 4);

        // service-level replay mapping
        List<AppRunEventVO> all = eventService.listAfter(runId, 0, 500);
        assertThat(all).extracting(AppRunEventVO::getSeq).containsExactly(1, 2, 3, 4);
        assertThat(all).extracting(AppRunEventVO::getType).containsExactly(
                "run_status", "text_delta", "text_delta", "run_finished");
        assertThat(all).allSatisfy(event -> {
            assertThat(event.getAppId()).isEqualTo(appId);
            assertThat(event.getRunId()).isEqualTo(runId);
            assertThat(Instant.parse(event.getTimestamp())).isNotNull();
            assertThat(event.getAgentId()).isEqualTo(builderAgentId);
            assertThat(event.getName()).isEqualTo(AppConstants.BUILDER_AGENT_NAME);
        });
        assertThat(payloadMap(all.get(0).getPayload()))
                .containsEntry("status", "RUNNING")
                .containsEntry("phase", "BUILDING");
        assertThat(payloadMap(all.get(1).getPayload())).containsEntry("text", "你好，应用已生成");
        assertThat(payloadMap(all.get(3).getPayload()))
                .containsEntry("status", "SUCCEEDED")
                .containsEntry("versionNo", 0);
        assertThat(eventService.maxSeq(runId)).isEqualTo(4);

        List<AppRunEventVO> after = eventService.listAfter(runId, 2, 500);
        assertThat(after).extracting(AppRunEventVO::getSeq).containsExactly(3, 4);
        assertThat(after).extracting(AppRunEventVO::getType).containsExactly("text_delta", "run_finished");
        assertThat(eventService.listAfter(runId, 4, 500)).isEmpty();

        // --- HTTP replay + detail + list ---
        JsonNode replay = json(get("/apps/" + appId + "/runs/" + runId + "/events/replay?afterSeq=2", tokenA));
        assertThat(replay.path("code").asText()).isEqualTo("0");
        assertThat(replay.path("data")).hasSize(2);
        assertThat(replay.path("data").get(0).path("seq").asInt()).isEqualTo(3);
        assertThat(replay.path("data").get(0).path("type").asText()).isEqualTo("text_delta");
        assertThat(replay.path("data").get(0).path("payload").path("text").asText()).isEqualTo("第二段增量");
        assertThat(replay.path("data").get(1).path("seq").asInt()).isEqualTo(4);
        assertThat(replay.path("data").get(1).path("payload").path("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(Instant.parse(replay.path("data").get(0).path("timestamp").asText())).isNotNull();

        JsonNode detail = json(get("/apps/" + appId + "/runs/" + runId, tokenA));
        assertThat(detail.path("code").asText()).isEqualTo("0");
        JsonNode runData = detail.path("data");
        assertThat(runData.path("id").asText()).isEqualTo(runId);
        assertThat(runData.path("runId").asText()).isEqualTo(runId);
        assertThat(runData.path("appId").asText()).isEqualTo(appId);
        assertThat(runData.path("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(runData.path("phase").asText()).isEqualTo("DONE");
        assertThat(runData.path("baseVersionId").asText()).isEqualTo(v0Id);
        assertThat(runData.path("resultVersionId").asText()).isEqualTo(v0Id);
        assertThat(runData.path("resultVersionNo").asInt()).isZero();
        assertThat(runData.path("modelName").asText()).isEqualTo("it-mock-model");
        assertThat(runData.path("createTime").isNull()).isFalse();
        assertThat(runData.path("endTime").isNull()).isFalse();

        JsonNode list = json(get("/apps/" + appId + "/runs?limit=20", tokenA));
        assertThat(list.path("code").asText()).isEqualTo("0");
        assertThat(list.path("data")).hasSize(1);
        assertThat(list.path("data").get(0).path("runId").asText()).isEqualTo(runId);

        // --- SSE: full replay with ?satoken= query (SSE contract), stream closes after terminal ---
        HttpResult fullSse = sse("/apps/" + appId + "/runs/" + runId + "/events?satoken=" + encode(tokenA));
        assertThat(fullSse.status()).isEqualTo(200);
        assertThat(fullSse.headers().firstValue("content-type").orElse("")).contains("text/event-stream");
        List<SseFrame> fullFrames = parseSse(fullSse.body());
        assertThat(fullFrames).extracting(SseFrame::id).containsExactly(1, 2, 3, 4);
        assertThat(fullFrames).extracting(SseFrame::event)
                .containsExactly("run_status", "text_delta", "text_delta", "run_finished");
        for (SseFrame frame : fullFrames) {
            assertThat(frame.data()).isNotNull();
            JsonNode data = JSON.readTree(frame.data());
            assertThat(data.path("appId").asText()).isEqualTo(appId);
            assertThat(data.path("runId").asText()).isEqualTo(runId);
            assertThat(data.path("seq").asInt()).isEqualTo(frame.id());
            assertThat(data.path("type").asText()).isEqualTo(frame.event());
            assertThat(Instant.parse(data.path("timestamp").asText())).isNotNull();
        }
        assertThat(JSON.readTree(fullFrames.get(1).data()).path("payload").path("text").asText())
                .isEqualTo("你好，应用已生成");

        // afterSeq query: only events after the cursor are sent
        HttpResult afterSeqSse = sse("/apps/" + appId + "/runs/" + runId + "/events?satoken=" + encode(tokenA)
                + "&afterSeq=2");
        assertThat(afterSeqSse.status()).isEqualTo(200);
        assertThat(parseSse(afterSeqSse.body())).extracting(SseFrame::id).containsExactly(3, 4);

        // Last-Event-ID header is honored as well
        HttpResult lastEventIdSse = sse("/apps/" + appId + "/runs/" + runId
                + "/events?satoken=" + encode(tokenA), "2");
        assertThat(lastEventIdSse.status()).isEqualTo(200);
        List<SseFrame> resumed = parseSse(lastEventIdSse.body());
        assertThat(resumed).extracting(SseFrame::id).containsExactly(3, 4);
        assertThat(resumed).extracting(SseFrame::event).containsExactly("text_delta", "run_finished");

        // SSE requires ownership: another user must not receive frames or a 200 event stream
        HttpResult foreignSse = sse("/apps/" + appId + "/runs/" + runId + "/events?satoken=" + encode(tokenB));
        assertThat(foreignSse.status()).as("foreign SSE is rejected as an SSE error frame (body=%s)",
                truncate(foreignSse.body())).isEqualTo(200);
        assertThat(foreignSse.headers().firstValue("content-type").orElse("")).contains("text/event-stream");
        List<SseFrame> foreignFrames = parseSse(foreignSse.body());
        assertThat(foreignFrames).hasSize(1);
        SseFrame foreignFrame = foreignFrames.get(0);
        assertThat(foreignFrame.event()).isEqualTo("error");
        assertThat(foreignFrame.id()).isNull();
        JsonNode foreignEvent = JSON.readTree(foreignFrame.data());
        assertThat(foreignEvent.path("type").asText()).isEqualTo("error");
        assertThat(foreignEvent.path("seq").asInt()).isZero();
        assertThat(foreignEvent.path("appId").asText()).isEqualTo(appId);
        assertThat(foreignEvent.path("runId").asText()).isEqualTo(runId);
        assertThat(foreignEvent.path("payload").path("code").asText())
                .isEqualTo(AppErrorCode.APP_NOT_FOUND.code());
        assertThat(foreignEvent.path("payload").path("message").asText()).isEqualTo("应用不存在或无权访问");
    }

    // ==================================================================
    // 7. restart recovery: SERVER_RESTARTED + baseline restore + unblocked submit
    // ==================================================================

    @Test
    @Order(7)
    void recoverInterruptedRunsMarksFailedRestoresRootAndUnblocksNewSubmissions() throws Exception {
        Assumptions.assumeTrue(appId != null, "prerequisite create test did not run");
        UserContext.set(loginUser(userAId, usernameA));
        Path appRoot = workspaceProperties.roomPath(userAId, appId).resolve("output");

        // dirty the application root as a half-finished run would, then persist a non-terminal
        // run with no execution thread (simulating a backend crash)
        Files.writeString(appRoot.resolve("half-written.txt"), "partial output from a crashed run");
        Files.writeString(appRoot.resolve("src/App.tsx"), "export default function Broken() { return null; }");
        Files.deleteIfExists(appRoot.resolve("index.html"));
        assertThat(snapshotSupport.computeTreeStats(appRoot).treeHash())
                .as("dirty root must differ from the active version snapshot")
                .isNotEqualTo(v0TreeHash);

        // recoverInterruptedRuns scans the whole shared t_app_run table (it is the startup
        // recovery entry point). Wait for other sessions' in-flight runs to finish first and,
        // if the shared database stays busy, skip instead of marking foreign runs FAILED.
        boolean quiesced = awaitQuietly(20_000,
                () -> count("SELECT count(*) FROM t_app_run WHERE status IN "
                        + "('QUEUED','PREPARING','RUNNING','VERIFYING','SAVING') AND room_id <> ?", appId) == 0);
        Assumptions.assumeTrue(quiesced,
                "another session has active app runs in the shared database; skipping the global "
                        + "recovery call to avoid marking foreign in-flight runs as SERVER_RESTARTED");

        String crashedRunId = "itbt-run-crashed-" + suffix;
        jdbc.update("INSERT INTO t_app_run (id, room_id, user_id, agent_id, prompt, status, phase, base_version_id, "
                        + "model_config_id, model_name, create_time, updated_time) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
                crashedRunId, appId, userAId, builderAgentId, "崩溃前运行中的需求", "RUNNING", "BUILDING", v0Id,
                "itbt-model-" + suffix, "it-mock-model");

        runCoordinator.recoverInterruptedRuns();

        // run row converged to FAILED / SERVER_RESTARTED
        Map<String, Object> recovered = one("SELECT status, phase, error_code, error_message, end_time, result_version_id "
                + "FROM t_app_run WHERE id = ?", crashedRunId);
        assertThat(recovered.get("status")).isEqualTo(AppRunStatus.FAILED.name());
        assertThat(recovered.get("phase")).isEqualTo("DONE");
        assertThat(recovered.get("error_code")).isEqualTo("SERVER_RESTARTED");
        assertThat(recovered.get("error_message")).isEqualTo("服务重启，运行已中断，请重新提交需求");
        assertThat(recovered.get("end_time")).isNotNull();
        assertThat(recovered.get("result_version_id")).isNull();

        // terminal events persisted for replay
        List<Map<String, Object>> events = jdbc.queryForList(
                "SELECT seq, type, agent_id, agent_name, payload::text AS payload FROM t_app_run_event "
                        + "WHERE run_id = ? ORDER BY seq", crashedRunId);
        assertThat(events).extracting(row -> row.get("type")).containsExactly("error", "run_status", "run_finished");
        assertThat(events).extracting(row -> number(row, "seq")).containsExactly(1, 2, 3);
        assertThat(events).allSatisfy(row -> {
            assertThat(row.get("agent_id")).isEqualTo(builderAgentId);
            assertThat(row.get("agent_name")).isEqualTo(AppConstants.BUILDER_AGENT_NAME);
        });
        JsonNode errorPayload = JSON.readTree((String) events.get(0).get("payload"));
        assertThat(errorPayload.path("code").asText()).isEqualTo("SERVER_RESTARTED");
        assertThat(errorPayload.path("message").asText()).contains("服务重启");
        JsonNode finishedPayload = JSON.readTree((String) events.get(2).get("payload"));
        assertThat(finishedPayload.path("status").asText()).isEqualTo("FAILED");
        assertThat(finishedPayload.path("errorCode").asText()).isEqualTo("SERVER_RESTARTED");

        // application root restored to the active version; active pointer unchanged
        assertThat(appRoot.resolve("half-written.txt")).doesNotExist();
        assertThat(appRoot.resolve("dist")).doesNotExist();
        assertNoInstalledModulesOnHost(appRoot);
        assertThat(appRoot.resolve("index.html")).isRegularFile();
        assertThat(Files.readString(appRoot.resolve("src/App.tsx")))
                .isNotEqualTo("export default function Broken() { return null; }");
        assertThat(snapshotSupport.computeTreeStats(appRoot).treeHash())
                .as("root restored to the v0 snapshot")
                .isEqualTo(v0TreeHash);
        assertThat(one("SELECT active_version_id FROM t_chat_room WHERE id = ?", appId).get("active_version_id"))
                .isEqualTo(v0Id);

        // a new submission is not blocked by the recovered run
        SubmitRunRequest request = runRequest("重启后重新提交");
        request.setClientRequestId("itbt-recovery-" + suffix);
        SubmitRunVO submitted = runCoordinator.submitRun(appId, request);
        assertThat(submitted.isCreated()).isTrue();
        assertThat(submitted.getStatus()).isEqualTo(AppRunStatus.QUEUED.name());
        String newRunId = submitted.getRunId();
        // rows for this app: the SSE replay run (order 5), the crashed run and the new run
        assertThat(count("SELECT count(*) FROM t_app_run WHERE room_id = ?", appId)).isEqualTo(3);

        // stop the new run (the executor starts asynchronously) and wait for a clean terminal state
        CancelRunVO cancel = runCoordinator.cancelRun(appId, newRunId);
        assertThat(cancel.getRunId()).isEqualTo(newRunId);
        awaitUntil("new run to reach a terminal state", 90_000, () -> {
            String status = (String) one("SELECT status FROM t_app_run WHERE id = ?", newRunId).get("status");
            AppRunStatus parsed = AppRunStatus.parse(status);
            int finished = count("SELECT count(*) FROM t_app_run_event WHERE run_id = ? AND type = 'run_finished'", newRunId);
            return parsed != null && parsed.isTerminal() && finished >= 1;
        });
        awaitUntil("run execution handle to be released", 10_000, () -> !runCoordinator.isExecuting(newRunId));

        Map<String, Object> newRun = one("SELECT status, error_code, error_message, result_version_id, end_time "
                + "FROM t_app_run WHERE id = ?", newRunId);
        assertThat((String) newRun.get("status")).isIn(AppRunStatus.CANCELLED.name(), AppRunStatus.FAILED.name());
        assertThat(newRun.get("result_version_id")).isNull();
        assertThat(newRun.get("end_time")).isNotNull();
        assertThat(newRun.get("error_code")).isNotNull();
        assertThat(count("SELECT count(*) FROM t_app_run WHERE room_id = ? AND status IN "
                + "('QUEUED','PREPARING','RUNNING','VERIFYING','SAVING')", appId))
                .as("no run may remain active after cancel/failure")
                .isZero();
        List<Map<String, Object>> newEvents = jdbc.queryForList(
                "SELECT seq, type, payload::text AS payload FROM t_app_run_event WHERE run_id = ? ORDER BY seq", newRunId);
        assertThat(newEvents).extracting(row -> row.get("type")).contains("error", "run_finished");
        assertThat(newEvents).extracting(row -> number(row, "seq"))
                .isSorted()
                .doesNotHaveDuplicates();
        Map<String, Object> lastNewEvent = newEvents.get(newEvents.size() - 1);
        assertThat(lastNewEvent.get("type")).isEqualTo("run_finished");

        // the app is back on its active version and the root is clean after the stopped run
        assertThat(one("SELECT active_version_id FROM t_chat_room WHERE id = ?", appId).get("active_version_id"))
                .isEqualTo(v0Id);
        assertThat(snapshotSupport.computeTreeStats(appRoot).treeHash()).isEqualTo(v0TreeHash);
    }

    // ==================================================================
    // 8. preview + idempotent activation (only when the runtime image exists)
    // ==================================================================

    @Test
    @Order(8)
    void ensurePreviewStartsTheRealContainerAndActivationIsIdempotentWhenImageExists() throws Exception {
        Assumptions.assumeTrue(appId != null, "prerequisite create test did not run");
        Assumptions.assumeTrue(dockerImageExists(),
                "runtime image " + RUNTIME_IMAGE + " is not built; preview startup assertions skipped "
                        + "(see order-9 test for the graceful B020001 path)");
        UserContext.set(loginUser(userAId, usernameA));

        AppPreviewVO preview = appService.ensurePreview(appId);
        assertThat(preview.getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(preview.getPort()).isEqualTo(previewPort);
        assertThat(preview.getUrl()).isEqualTo("http://127.0.0.1:" + previewPort);
        assertThat(preview.getActiveVersionId()).isEqualTo(v0Id);

        // the preview URL is reachable without any auth token and serves the Vite app
        HttpResult page = getAbsolute(preview.getUrl() + "/");
        assertThat(page.status()).as("preview HTTP status, body=%s", truncate(page.body())).isEqualTo(200);
        assertThat(page.body()).contains("id=\"root\"");

        Map<String, Object> previewRow = one("SELECT status, container_name, host_port FROM t_app_preview WHERE room_id = ?", appId);
        assertThat(previewRow.get("status")).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(previewRow.get("container_name")).isEqualTo("hh-app-" + appId);
        assertThat(number(previewRow, "host_port")).isEqualTo(previewPort);
        ProcessResult running = runProcess(10, "docker", "inspect", "-f", "{{.State.Running}}", "hh-app-" + appId);
        assertThat(running.exitCode()).isZero();
        assertThat(running.output().trim()).isEqualTo("true");

        // activating the already-active version is idempotent: same origin/port, preview healthy
        ActivateVersionVO activated = appService.activateVersion(appId, v0Id);
        assertThat(activated.getActiveVersionId()).isEqualTo(v0Id);
        assertThat(activated.getActiveVersionNo()).isZero();
        assertThat(activated.getPreview()).isNotNull();
        assertThat(activated.getPreview().getStatus()).isEqualTo(AppConstants.PREVIEW_STATUS_RUNNING);
        assertThat(activated.getPreview().getPort()).isEqualTo(previewPort);
        assertThat(activated.getPreview().getUrl()).isEqualTo("http://127.0.0.1:" + previewPort);
        assertThat(one("SELECT active_version_id FROM t_chat_room WHERE id = ?", appId).get("active_version_id"))
                .isEqualTo(v0Id);

        // HTTP GET /apps/{id}/preview also ensures and returns RUNNING with the stable port
        JsonNode previewApi = json(get("/apps/" + appId + "/preview", tokenA));
        assertThat(previewApi.path("code").asText()).isEqualTo("0");
        assertThat(previewApi.path("data").path("status").asText()).isEqualTo("RUNNING");
        assertThat(previewApi.path("data").path("port").asInt()).isEqualTo(previewPort);
        assertThat(previewApi.path("data").path("activeVersionId").asText()).isEqualTo(v0Id);
    }

    // ==================================================================
    // 9. missing runtime image: preview fails gracefully with B020001 (only when absent)
    // ==================================================================

    @Test
    @Order(9)
    void previewFailsGracefullyWithB020001WhenRuntimeImageIsMissing() {
        Assumptions.assumeTrue(appId != null, "prerequisite create test did not run");
        Assumptions.assumeTrue(!dockerImageExists(),
                "runtime image " + RUNTIME_IMAGE + " exists; missing-image path not applicable");
        UserContext.set(loginUser(userAId, usernameA));

        assertThatThrownBy(() -> appService.ensurePreview(appId))
                .isInstanceOf(ServiceException.class)
                .satisfies(ex -> assertThat(((ServiceException) ex).getErrorCode())
                        .isEqualTo(AppErrorCode.APP_RUNTIME_UNAVAILABLE.code()));

        // idempotent activation still needs a healthy preview and reports the runtime failure
        assertThatThrownBy(() -> appService.activateVersion(appId, v0Id))
                .isInstanceOf(ServiceException.class)
                .satisfies(ex -> assertThat(((ServiceException) ex).getErrorCode())
                        .isEqualTo(AppErrorCode.APP_RUNTIME_UNAVAILABLE.code()));

        // the failure is recorded on the preview row, the active version is not switched/corrupted
        Map<String, Object> previewRow = one("SELECT status, last_error, host_port FROM t_app_preview WHERE room_id = ?", appId);
        assertThat(previewRow.get("status")).isEqualTo(AppConstants.PREVIEW_STATUS_ERROR);
        assertThat(String.valueOf(previewRow.get("last_error"))).contains("应用运行时");
        assertThat(number(previewRow, "host_port")).as("port stays fixed even when the runtime fails")
                .isEqualTo(previewPort);
        assertThat(one("SELECT active_version_id FROM t_chat_room WHERE id = ?", appId).get("active_version_id"))
                .isEqualTo(v0Id);
        assertThat(count("SELECT count(*) FROM t_app_run WHERE room_id = ? AND status IN "
                + "('QUEUED','PREPARING','RUNNING','VERIFYING','SAVING')", appId)).isZero();
    }

    // ==================================================================
    // 10. unauthenticated requests: 401 + A000401 (JSON), empty 401 for SSE
    // ==================================================================

    @Test
    @Order(10)
    void unauthenticatedRequestsReturn401JsonAndEmpty401ForSse() {
        Assumptions.assumeTrue(appId != null, "prerequisite create test did not run");

        HttpResult api = get("/apps", null);
        assertThat(api.status()).as("unauthenticated API status").isEqualTo(401);
        JsonNode body = json(api);
        assertThat(body.path("code").asText()).isEqualTo("A000401");
        assertThat(body.path("message").asText()).contains("登录");
        assertThat(body.path("data").isNull()).isTrue();

        HttpResult sse = sse("/apps/" + appId + "/runs/any-run/events");
        assertThat(sse.status()).as("unauthenticated SSE status").isEqualTo(401);
        assertThat(sse.body()).isEmpty();
    }

    // ==================================================================
    // helpers: HTTP / SSE / JSON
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
        return send("GET", path, token, null, null);
    }

    private HttpResult post(String path, String token, String jsonBody) {
        return send("POST", path, token, jsonBody, null);
    }

    private HttpResult put(String path, String token, String jsonBody) {
        return send("PUT", path, token, jsonBody, null);
    }

    private HttpResult delete(String path, String token) {
        return send("DELETE", path, token, null, null);
    }

    private HttpResult send(String method, String path, String token, String jsonBody, String accept) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/hh" + path))
                .timeout(Duration.ofSeconds(30));
        if (token != null) {
            builder.header("satoken", token);
        }
        if (accept != null) {
            builder.header("Accept", accept);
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

    private HttpResult sse(String pathWithQuery) {
        return sse(pathWithQuery, null);
    }

    private HttpResult sse(String pathWithQuery, String lastEventId) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/hh" + pathWithQuery))
                .timeout(Duration.ofSeconds(25))
                .header("Accept", "text/event-stream");
        if (lastEventId != null) {
            builder.header("Last-Event-ID", lastEventId);
        }
        try {
            HttpResponse<String> response = http.send(builder.GET().build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return new HttpResult(response.statusCode(), response.body(), response.headers());
        } catch (Exception ex) {
            throw new IllegalStateException("SSE " + pathWithQuery + " failed: " + ex.getMessage(), ex);
        }
    }

    private HttpResult getAbsolute(String absoluteUrl) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(absoluteUrl))
                    .timeout(Duration.ofSeconds(10))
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
            throw new AssertionError("response is not JSON (status=" + result.status() + "): " + truncate(result.body()), ex);
        }
    }

    private void assertForbidden(HttpResult result, String what) {
        assertThat(result.status()).as("%s HTTP status", what).isEqualTo(200);
        JsonNode body = json(result);
        assertThat(body.path("code").asText()).as("%s must be rejected with A020004", what)
                .isEqualTo(AppErrorCode.APP_NOT_FOUND.code());
        assertThat(body.path("message").asText()).isEqualTo("应用不存在或无权访问");
        assertThat(body.path("data").isNull() || body.path("data").isMissingNode()).isTrue();
    }

    private void assertFileRejected(HttpResult result, String expectedMessage) {
        assertThat(result.status()).isEqualTo(200);
        JsonNode body = json(result);
        assertThat(body.path("code").asText()).isNotEqualTo("0");
        assertThat(body.path("message").asText()).as("body=%s", truncate(result.body())).isEqualTo(expectedMessage);
    }

    /**
     * Parses an SSE response body into frames. Multiple {@code data:} lines of a frame are
     * joined with {@code \n}; comment-only frames (heartbeat) are ignored.
     */
    private static List<SseFrame> parseSse(String body) {
        List<SseFrame> frames = new ArrayList<>();
        String normalized = body.replace("\r\n", "\n").replace('\r', '\n');
        for (String block : normalized.split("\n\n")) {
            if (block.isBlank()) {
                continue;
            }
            Integer id = null;
            String event = null;
            StringBuilder data = new StringBuilder();
            boolean sawField = false;
            for (String line : block.split("\n", -1)) {
                if (line.startsWith(":")) {
                    continue;
                }
                if (line.startsWith("id:")) {
                    id = Integer.parseInt(line.substring(3).trim());
                    sawField = true;
                } else if (line.startsWith("event:")) {
                    event = line.substring(6).trim();
                    sawField = true;
                } else if (line.startsWith("data:")) {
                    if (data.length() > 0) {
                        data.append('\n');
                    }
                    String value = line.substring(5);
                    if (value.startsWith(" ")) {
                        value = value.substring(1);
                    }
                    data.append(value);
                    sawField = true;
                }
            }
            if (sawField) {
                frames.add(new SseFrame(id, event, data.length() == 0 ? null : data.toString()));
            }
        }
        return frames;
    }

    // ==================================================================
    // helpers: DB / files / processes / misc
    // ==================================================================

    private Map<String, Object> one(String sql, Object... args) {
        List<Map<String, Object>> rows = jdbc.queryForList(sql, args);
        assertThat(rows).as("expected exactly one row for: %s", sql).hasSize(1);
        return rows.get(0);
    }

    private int count(String sql, Object... args) {
        Integer value = jdbc.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    private static int number(Map<String, Object> row, String column) {
        Object value = row.get(column);
        assertThat(value).as("column %s", column).isInstanceOf(Number.class);
        return ((Number) value).intValue();
    }

    private static LoginUser loginUser(String userId, String username) {
        return LoginUser.builder().userId(userId).username(username).role("user").build();
    }

    private static SubmitRunRequest runRequest(String prompt) {
        SubmitRunRequest request = new SubmitRunRequest();
        request.setPrompt(prompt);
        return request;
    }

    private static Map<String, Object> payload(Object... keyValues) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < keyValues.length; i += 2) {
            map.put(String.valueOf(keyValues[i]), keyValues[i + 1]);
        }
        return map;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> payloadMap(Object payload) {
        return (Map<String, Object>) payload;
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private static String truncate(String value) {
        if (value == null) {
            return null;
        }
        return value.length() <= 500 ? value : value.substring(0, 500) + "...";
    }

    private static void awaitUntil(String description, long timeoutMillis, BooleanSupplier condition) {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            try {
                Thread.sleep(100);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new AssertionError("interrupted while waiting for " + description, ex);
            }
        }
        throw new AssertionError("timed out waiting for " + description + " after " + timeoutMillis + "ms");
    }

    private static boolean awaitQuietly(long timeoutMillis, BooleanSupplier condition) {
        long deadline = System.currentTimeMillis() + timeoutMillis;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return true;
            }
            try {
                Thread.sleep(250);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return condition.getAsBoolean();
    }

    private static boolean dockerImageExists() {
        return runProcess(15, "docker", "image", "inspect", RUNTIME_IMAGE).exitCode() == 0;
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
                Thread.sleep(400);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    /**
     * Host output must never contain installed node_modules: Docker creates only an empty
     * mount-point directory for the named {@code hh-app-{appId}-modules} volume, while the
     * installed dependencies live inside that volume (and are excluded from snapshots/trees).
     */
    private static void assertNoInstalledModulesOnHost(Path appRoot) throws IOException {
        Path hostModules = appRoot.resolve("node_modules");
        if (Files.isDirectory(hostModules)) {
            try (Stream<Path> children = Files.list(hostModules)) {
                assertThat(children.count())
                        .as("host output/node_modules must not contain installed modules; only an empty "
                                + "Docker volume mount-point directory is tolerated")
                        .isZero();
            }
        }
    }

    private record HttpResult(int status, String body, java.net.http.HttpHeaders headers) {
    }

    private record SseFrame(Integer id, String event, String data) {
    }

    private record ProcessResult(int exitCode, String output) {
    }
}
