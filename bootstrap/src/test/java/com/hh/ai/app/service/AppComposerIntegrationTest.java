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
import com.hh.ai.app.enums.AppErrorCode;
import com.hh.ai.config.WorkspaceProperties;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.util.StreamUtils;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Real-DB/real-HTTP integration for the composer additions (attachments + conversation
 * capabilities + run submission validation + idempotent migration): Spring Boot context, real
 * PostgreSQL, real Redis, real Sa-Token login and real multipart / raw-image HTTP handling.
 *
 * <p>Enabled only with {@code HH_DOCKER_TESTS=true} so the default {@code mvn test} stays
 * hermetic. APP rooms are inserted directly via JDBC and rejected run submissions never reach
 * execution (no Docker runtime / model call / preview container is touched).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"hh.app.cleanup-interval=PT12H"})
@EnabledIfEnvironmentVariable(named = "HH_DOCKER_TESTS", matches = "true")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AppComposerIntegrationTest {

    private static final String PASSWORD = "ItPass123!";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final AtomicInteger SEQ = new AtomicInteger();

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private WorkspaceProperties workspaceProperties;
    @Autowired
    private AppProperties appProperties;

    /** Prevents startup recovery from mutating other sessions' active runs in the shared dev DB. */
    @MockitoBean
    private AppRecoveryRunner appRecoveryRunner;

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .version(HttpClient.Version.HTTP_1_1)
            .build();

    private String suffix;
    private String usernameA;
    private String usernameB;
    private String userAId;
    private String userBId;
    private String tokenA;
    private String tokenB;
    private String modelId;

    @BeforeAll
    void prepareUsers() {
        suffix = Long.toString(System.nanoTime(), 36);
        usernameA = "itcomp_a_" + suffix;
        usernameB = "itcomp_b_" + suffix;
        userAId = "itcomp-a-" + suffix;
        userBId = "itcomp-b-" + suffix;
        jdbc.update("INSERT INTO t_user (id, username, password, role, deleted) VALUES (?, ?, ?, ?, 0)",
                userAId, usernameA, PASSWORD, "user");
        jdbc.update("INSERT INTO t_user (id, username, password, role, deleted) VALUES (?, ?, ?, ?, 0)",
                userBId, usernameB, PASSWORD, "user");
        tokenA = login(usernameA, PASSWORD);
        tokenB = login(usernameB, PASSWORD);
        assertThat(tokenA).isNotBlank();
        assertThat(tokenB).isNotBlank();
        // user A has an enabled text-only default model; user B has none (not needed)
        modelId = "itcomp-model-" + suffix;
        jdbc.update("INSERT INTO t_model_config (id, user_id, name, provider, api_key, endpoint_url, "
                        + "model_name, enabled, supports_vision, deleted) "
                        + "VALUES (?, ?, ?, 'openai', 'sk-test', 'http://127.0.0.1:1/v1', 'gpt-4o-mini', 1, 0, 0)",
                modelId, userAId, "默认模型");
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
        try {
            jdbc.update("DELETE FROM t_app_run_event WHERE app_id IN "
                    + "(SELECT id FROM t_chat_room WHERE owner_id IN (?, ?))", userAId, userBId);
            jdbc.update("DELETE FROM t_app_run WHERE room_id IN "
                    + "(SELECT id FROM t_chat_room WHERE owner_id IN (?, ?))", userAId, userBId);
            jdbc.update("DELETE FROM t_app_attachment WHERE user_id IN (?, ?)", userAId, userBId);
            jdbc.update("DELETE FROM t_app_conversation WHERE room_id IN "
                    + "(SELECT id FROM t_chat_room WHERE owner_id IN (?, ?))", userAId, userBId);
            jdbc.update("DELETE FROM t_chat_message WHERE room_id IN "
                    + "(SELECT id FROM t_chat_room WHERE owner_id IN (?, ?))", userAId, userBId);
            jdbc.update("DELETE FROM t_chat_room WHERE owner_id IN (?, ?)", userAId, userBId);
            jdbc.update("DELETE FROM t_agent WHERE user_id IN (?, ?)", userAId, userBId);
            jdbc.update("DELETE FROM t_skill_package WHERE user_id IN (?, ?)", userAId, userBId);
            jdbc.update("DELETE FROM t_mcp_config WHERE user_id IN (?, ?)", userAId, userBId);
            jdbc.update("DELETE FROM t_model_config WHERE user_id IN (?, ?)", userAId, userBId);
            jdbc.update("DELETE FROM t_user WHERE id IN (?, ?)", userAId, userBId);
        } catch (RuntimeException ex) {
            System.err.println("[AppComposerIntegrationTest] DB cleanup issue: " + ex.getMessage());
        }
        deleteRecursively(workspaceProperties.basePath().resolve(userAId));
        deleteRecursively(workspaceProperties.basePath().resolve(userBId));
        deleteRecursively(appProperties.snapshotRoot(workspaceProperties.basePath()).resolve(userAId));
        deleteRecursively(appProperties.snapshotRoot(workspaceProperties.basePath()).resolve(userBId));
    }

    // ==================================================================
    // migration idempotency / schema shape
    // ==================================================================

    @Test
    void composerMigrationIsIdempotentAndLeavesTheExpectedSchema() throws IOException {
        String sql = StreamUtils.copyToString(
                new ClassPathResource("sql/2026-12-26-app-composer.sql").getInputStream(), StandardCharsets.UTF_8);

        // the context startup already ran the script once; running it twice more must stay clean
        jdbc.execute(sql);
        jdbc.execute(sql);

        assertThat(columnsOf("t_app_conversation")).contains("skill_ids", "mcp_config_ids");
        assertThat(columnsOf("t_chat_message")).contains("capabilities", "attachments");
        assertThat(columnsOf("t_app_run")).contains("capabilities", "attachments");
        assertThat(columnsOf("t_app_attachment")).containsExactlyInAnyOrder(
                "id", "room_id", "user_id", "conversation_id", "file_name", "mime_type",
                "size_bytes", "storage_name", "create_time");
        assertThat(count("SELECT count(*) FROM pg_indexes WHERE tablename = 't_app_attachment' "
                + "AND indexname = 'idx_app_attachment_room'")).isEqualTo(1);
    }

    // ==================================================================
    // attachments over HTTP
    // ==================================================================

    @Test
    void attachmentUploadReadDeleteOverHttpEnforcesOwnershipAndStoresOutsideOutput() {
        String appA = insertAppRoom(userAId);
        String appB = insertAppRoom(userBId);
        byte[] png = pngBytes();

        HttpResult uploaded = upload(appA, tokenA, "ref-image.png", "image/png", png);
        assertThat(uploaded.json().path("code").asText()).as("upload body: %s", uploaded.raw()).isEqualTo("0");
        JsonNode descriptor = uploaded.json().path("data");
        String attachmentId = descriptor.path("id").asText();
        assertThat(attachmentId).isNotBlank();
        assertThat(descriptor.path("fileName").asText()).isEqualTo("ref-image.png");
        assertThat(descriptor.path("mimeType").asText()).isEqualTo("image/png");
        assertThat(descriptor.path("sizeBytes").asLong()).isEqualTo(png.length);

        // stored under {workspace}/{userId}/{appId}/attachments, outside output
        Path workspaceApp = workspaceProperties.roomPath(userAId, appA);
        Path storedFile = workspaceApp.resolve("attachments").resolve(attachmentId + ".png");
        assertThat(storedFile).exists().hasBinaryContent(png);
        assertThat(workspaceApp.resolve("output")).doesNotExist();
        assertThat(count("SELECT count(*) FROM t_app_attachment WHERE id = ? AND room_id = ? AND user_id = ?",
                attachmentId, appA, userAId)).isEqualTo(1);

        // raw read with header token: exact bytes, real mime and private cache header
        HttpResult raw = getRaw("/apps/" + appA + "/attachments/" + attachmentId, tokenA);
        assertThat(raw.status()).isEqualTo(200);
        assertThat(raw.header("content-type")).startsWith("image/png");
        assertThat(raw.header("cache-control")).isEqualTo("private, max-age=3600");
        assertThat(raw.bytes()).isEqualTo(png);

        // raw read through ?satoken= (used by <img> tags) works without the header
        HttpResult viaQuery = getRaw("/apps/" + appA + "/attachments/" + attachmentId + "?satoken=" + tokenA, null);
        assertThat(viaQuery.status()).isEqualTo(200);
        assertThat(viaQuery.header("content-type")).startsWith("image/png");
        assertThat(viaQuery.bytes()).isEqualTo(png);

        // foreign app owner cannot read/delete it; no image bytes leak
        HttpResult foreignApp = getRaw("/apps/" + appA + "/attachments/" + attachmentId, tokenB);
        assertThat(foreignApp.json().path("code").asText()).isEqualTo(AppErrorCode.APP_NOT_FOUND.code());
        assertThat(foreignApp.bytes()).isNotEqualTo(png);
        JsonNode foreignDelete = deleteJson("/apps/" + appA + "/attachments/" + attachmentId, tokenB);
        assertThat(foreignDelete.path("code").asText()).isEqualTo(AppErrorCode.APP_NOT_FOUND.code());
        assertThat(count("SELECT count(*) FROM t_app_attachment WHERE id = ?", attachmentId)).isEqualTo(1);

        // an attachment of app B is unreachable through app A, even for its own user
        String otherId = upload(appB, tokenB, "b.png", "image/png", png)
                .json().path("data").path("id").asText();
        HttpResult crossApp = getRaw("/apps/" + appA + "/attachments/" + otherId, tokenA);
        assertThat(crossApp.json().path("code").asText()).isEqualTo(AppErrorCode.APP_ATTACHMENT_UNAVAILABLE.code());
        assertThat(crossApp.bytes()).isNotEqualTo(png);
        JsonNode crossDelete = deleteJson("/apps/" + appA + "/attachments/" + otherId, tokenA);
        assertThat(crossDelete.path("code").asText()).isEqualTo("0");
        assertThat(count("SELECT count(*) FROM t_app_attachment WHERE id = ?", otherId))
                .as("deleting through the wrong app is an idempotent no-op").isEqualTo(1);

        // missing id on an owned app -> A020018, not an image
        HttpResult missing = getRaw("/apps/" + appA + "/attachments/does-not-exist", tokenA);
        assertThat(missing.json().path("code").asText()).isEqualTo(AppErrorCode.APP_ATTACHMENT_UNAVAILABLE.code());

        // delete removes row + file; repeating it is idempotent
        JsonNode deleted = deleteJson("/apps/" + appA + "/attachments/" + attachmentId, tokenA);
        assertThat(deleted.path("code").asText()).isEqualTo("0");
        assertThat(count("SELECT count(*) FROM t_app_attachment WHERE id = ?", attachmentId)).isZero();
        assertThat(storedFile).doesNotExist();
        assertThat(deleteJson("/apps/" + appA + "/attachments/" + attachmentId, tokenA).path("code").asText())
                .isEqualTo("0");

        // clean up app B's surviving attachment
        assertThat(deleteJson("/apps/" + appB + "/attachments/" + otherId, tokenB).path("code").asText())
                .isEqualTo("0");
    }

    @Test
    void attachmentUploadRejectsInvalidFormatSizeAndForeignAppsWithA020008() {
        String appA = insertAppRoom(userAId);

        // magic bytes win over filename / Content-Type
        HttpResult fake = upload(appA, tokenA, "fake.png", "image/png",
                "not really a png".getBytes(StandardCharsets.UTF_8));
        assertThat(fake.json().path("code").asText()).isEqualTo("A020008");
        assertThat(fake.json().path("message").asText()).isEqualTo("仅支持 PNG、JPEG、WebP、GIF 格式的图片。");

        // > 5MB rejected even with a valid PNG header
        HttpResult tooBig = upload(appA, tokenA, "big.png", "image/png",
                pngBytesOfSize((int) AppAttachmentService.MAX_ATTACHMENT_BYTES + 1));
        assertThat(tooBig.json().path("code").asText()).isEqualTo("A020008");
        assertThat(tooBig.json().path("message").asText()).isEqualTo("单张图片不能超过 5MB。");

        // empty file
        HttpResult empty = upload(appA, tokenA, "empty.png", "image/png", new byte[0]);
        assertThat(empty.json().path("code").asText()).isEqualTo("A020008");
        assertThat(empty.json().path("message").asText()).contains("不能为空");

        // foreign app owner cannot upload into app A
        HttpResult foreign = upload(appA, tokenB, "x.png", "image/png", pngBytes());
        assertThat(foreign.json().path("code").asText()).isEqualTo(AppErrorCode.APP_NOT_FOUND.code());

        // rejected uploads leave no rows and no files, and a valid upload still works afterwards
        assertThat(count("SELECT count(*) FROM t_app_attachment WHERE room_id = ?", appA)).isZero();
        HttpResult valid = upload(appA, tokenA, "ok.png", "image/png", pngBytes());
        assertThat(valid.json().path("code").asText()).isEqualTo("0");
        assertThat(valid.json().path("data").path("fileName").asText()).isEqualTo("ok.png");
    }

    // ==================================================================
    // conversation capabilities over HTTP
    // ==================================================================

    @Test
    void conversationCapabilitiesPersistValidateAndAllowActiveRuns() {
        String appA = insertAppRoom(userAId);
        String skill1 = insertSkill(userAId, "trip-map-builder", 1);
        String skill2 = insertSkill(userAId, "chart-helper", 1);
        String skillDisabled = insertSkill(userAId, "disabled-skill", 0);
        String skillForeign = insertSkill(userBId, "foreign-skill", 1);
        String mcp1 = insertMcp(userAId, "行情", 1);
        String mcpDisabled = insertMcp(userAId, "disabled-mcp", 0);
        String mcpForeign = insertMcp(userBId, "foreign-mcp", 1);

        // persist mounts on the default conversation -> list returns them as arrays
        JsonNode saved = putJson("/apps/" + appA + "/conversations/" + appA + "/capabilities", tokenA,
                capabilitiesBody(List.of(skill1, skill2), List.of(mcp1)));
        assertThat(saved.path("code").asText()).as("body: %s", saved).isEqualTo("0");
        assertThat(saved.path("data")).hasSize(1);
        JsonNode defaultVo = saved.path("data").get(0);
        assertThat(defaultVo.path("id").asText()).isEqualTo(appA);
        assertThat(defaultVo.path("current").asBoolean()).isTrue();
        assertThat(idsOf(defaultVo.path("skillIds"))).containsExactly(skill1, skill2);
        assertThat(idsOf(defaultVo.path("mcpConfigIds"))).containsExactly(mcp1);
        Map<String, Object> row = one("SELECT skill_ids::text AS skill_ids, mcp_config_ids::text AS mcp_config_ids "
                + "FROM t_app_conversation WHERE id = ?", appA);
        assertThat(stringList(row.get("skill_ids"))).containsExactly(skill1, skill2);
        assertThat(stringList(row.get("mcp_config_ids"))).containsExactly(mcp1);

        // a new conversation starts with empty mounts; the default conversation keeps its own
        JsonNode created = post("/apps/" + appA + "/conversations", tokenA, null).json();
        assertThat(created.path("code").asText()).isEqualTo("0");
        assertThat(created.path("data")).hasSize(2);
        String c1Id = appA + "-c1";
        JsonNode c1 = created.path("data").get(1);
        assertThat(c1.path("id").asText()).isEqualTo(c1Id);
        assertThat(c1.path("current").asBoolean()).isTrue();
        assertThat(idsOf(c1.path("skillIds"))).isEmpty();
        assertThat(idsOf(c1.path("mcpConfigIds"))).isEmpty();
        assertThat(idsOf(created.path("data").get(0).path("skillIds"))).containsExactly(skill1, skill2);
        assertThat(one("SELECT skill_ids::text AS skill_ids FROM t_app_conversation WHERE id = ?", c1Id)
                .get("skill_ids")).isNull();

        // switching back to the default conversation still reports its mounts
        JsonNode back = post("/apps/" + appA + "/conversations/" + appA + "/activate", tokenA, null).json();
        assertThat(idsOf(back.path("data").get(0).path("skillIds"))).containsExactly(skill1, skill2);

        // unavailable / disabled / foreign Skill -> A020016; MCP -> A020017; bad conversation -> A020015
        assertThat(putJson("/apps/" + appA + "/conversations/" + appA + "/capabilities", tokenA,
                capabilitiesBody(List.of(skillDisabled), List.of())).path("code").asText()).isEqualTo("A020016");
        assertThat(putJson("/apps/" + appA + "/conversations/" + appA + "/capabilities", tokenA,
                capabilitiesBody(List.of(skillForeign), List.of())).path("code").asText()).isEqualTo("A020016");
        assertThat(putJson("/apps/" + appA + "/conversations/" + appA + "/capabilities", tokenA,
                capabilitiesBody(List.of(), List.of(mcpDisabled))).path("code").asText()).isEqualTo("A020017");
        assertThat(putJson("/apps/" + appA + "/conversations/" + appA + "/capabilities", tokenA,
                capabilitiesBody(List.of(), List.of(mcpForeign))).path("code").asText()).isEqualTo("A020017");
        JsonNode unknownConversation = putJson("/apps/" + appA + "/conversations/" + appA + "-c9/capabilities",
                tokenA, capabilitiesBody(List.of(skill1), List.of()));
        assertThat(unknownConversation.path("code").asText()).isEqualTo("A020015");
        assertThat(unknownConversation.path("message").asText()).isEqualTo("会话不存在");
        // foreign app owner -> A020004
        assertThat(putJson("/apps/" + appA + "/conversations/" + appA + "/capabilities", tokenB,
                capabilitiesBody(List.of(skill1), List.of())).path("code").asText())
                .isEqualTo(AppErrorCode.APP_NOT_FOUND.code());

        // rejected calls never changed the persisted mounts
        Map<String, Object> unchanged = one("SELECT skill_ids::text AS skill_ids, mcp_config_ids::text AS mcp_config_ids "
                + "FROM t_app_conversation WHERE id = ?", appA);
        assertThat(stringList(unchanged.get("skill_ids"))).containsExactly(skill1, skill2);
        assertThat(stringList(unchanged.get("mcp_config_ids"))).containsExactly(mcp1);

        // capability writes are allowed while a run is active (front-end disables the toolbar itself)
        String activeRunId = "itcomp-run-" + suffix + "-" + SEQ.incrementAndGet();
        jdbc.update("INSERT INTO t_app_run (id, room_id, user_id, prompt, status, phase, create_time, updated_time) "
                + "VALUES (?, ?, ?, ?, 'QUEUED', 'QUEUED', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
                activeRunId, appA, userAId, "正在运行的需求");
        try {
            JsonNode cleared = putJson("/apps/" + appA + "/conversations/" + appA + "/capabilities", tokenA,
                    capabilitiesBody(List.of(), List.of()));
            assertThat(cleared.path("code").asText()).isEqualTo("0");
            assertThat(idsOf(cleared.path("data").get(0).path("skillIds"))).isEmpty();
            assertThat(idsOf(cleared.path("data").get(0).path("mcpConfigIds"))).isEmpty();
            Map<String, Object> clearedRow = one("SELECT skill_ids::text AS skill_ids, "
                    + "mcp_config_ids::text AS mcp_config_ids FROM t_app_conversation WHERE id = ?", appA);
            assertThat(stringList(clearedRow.get("skill_ids"))).isEmpty();
            assertThat(stringList(clearedRow.get("mcp_config_ids"))).isEmpty();
        } finally {
            jdbc.update("DELETE FROM t_app_run WHERE id = ?", activeRunId);
        }
    }

    // ==================================================================
    // run submission validation over HTTP
    // ==================================================================

    @Test
    void runSubmissionValidatesMountedCapabilitiesAttachmentsAndVisionOverHttp() {
        String appA = insertAppRoom(userAId);
        String appB = insertAppRoom(userBId);
        String skill = insertSkill(userAId, "trip-map-builder", 1);
        String skillDisabled = insertSkill(userAId, "disabled-skill", 0);
        String skillForeign = insertSkill(userBId, "foreign-skill", 1);
        String mcpDisabled = insertMcp(userAId, "disabled-mcp", 0);
        String mcpForeign = insertMcp(userBId, "foreign-mcp", 1);

        // unavailable Skill / MCP mounts are rejected before a run row is written
        assertThat(submitRun(appA, tokenA, runBody("挂载失效技能", List.of(skillDisabled), List.of(), List.of()))
                .path("code").asText()).isEqualTo("A020016");
        assertThat(submitRun(appA, tokenA, runBody("挂载他人技能", List.of(skillForeign), List.of(), List.of()))
                .path("code").asText()).isEqualTo("A020016");
        assertThat(submitRun(appA, tokenA, runBody("挂载失效 MCP", List.of(skill), List.of(mcpDisabled), List.of()))
                .path("code").asText()).isEqualTo("A020017");
        assertThat(submitRun(appA, tokenA, runBody("挂载他人 MCP", List.of(skill), List.of(mcpForeign), List.of()))
                .path("code").asText()).isEqualTo("A020017");

        // images: max 4 (A020008), ownership (A020018), vision model required (A020019)
        List<String> fiveIds = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            fiveIds.add(upload(appA, tokenA, "img-" + i + ".png", "image/png", pngBytes())
                    .json().path("data").path("id").asText());
        }
        JsonNode tooMany = submitRun(appA, tokenA, runBody("五张图", List.of(), List.of(), fiveIds));
        assertThat(tooMany.path("code").asText()).isEqualTo("A020008");
        assertThat(tooMany.path("message").asText()).isEqualTo("每次最多添加 4 张图片");

        String ownImage = fiveIds.get(0);
        JsonNode noVision = submitRun(appA, tokenA, runBody("看图实现", List.of(), List.of(), List.of(ownImage)));
        assertThat(noVision.path("code").asText()).isEqualTo("A020019");
        assertThat(noVision.path("message").asText())
                .isEqualTo("当前默认模型不支持图片输入，请先启用支持图片输入的模型或移除图片");

        // an image uploaded to another app (even as the same user) is unavailable here
        String foreignImage = upload(appB, tokenB, "foreign.png", "image/png", pngBytes())
                .json().path("data").path("id").asText();
        JsonNode foreignImageRun = submitRun(appA, tokenA,
                runBody("他人图片", List.of(), List.of(), List.of(foreignImage)));
        assertThat(foreignImageRun.path("code").asText()).isEqualTo("A020018");
        assertThat(foreignImageRun.path("message").asText()).isEqualTo("所选图片不存在或已失效，请重新上传");

        // unknown image id behaves the same
        assertThat(submitRun(appA, tokenA, runBody("失效图片", List.of(), List.of(), List.of("att-missing")))
                .path("code").asText()).isEqualTo("A020018");

        // user B cannot submit a run into app A
        assertThat(submitRun(appA, tokenB, runBody("越权构建", List.of(), List.of(), List.of()))
                .path("code").asText()).isEqualTo(AppErrorCode.APP_NOT_FOUND.code());

        // none of the rejected submissions persisted a run or a user message
        assertThat(count("SELECT count(*) FROM t_app_run WHERE room_id = ?", appA)).isZero();
        assertThat(count("SELECT count(*) FROM t_chat_message WHERE room_id = ?", appA)).isZero();
        // the default conversation mount was never modified by rejected submissions
        assertThat(one("SELECT skill_ids::text AS skill_ids FROM t_app_conversation WHERE id = ?", appA)
                .get("skill_ids")).isNull();

        // detail reports whether the default model accepts images (text-only now, vision after enabling)
        assertThat(get("/apps/" + appA, tokenA).json().path("data").path("defaultModelSupportsVision").asBoolean())
                .isFalse();
        jdbc.update("UPDATE t_model_config SET supports_vision = 1 WHERE id = ?", modelId);
        try {
            assertThat(get("/apps/" + appA, tokenA).json().path("data")
                    .path("defaultModelSupportsVision").asBoolean())
                    .isTrue();
        } finally {
            jdbc.update("UPDATE t_model_config SET supports_vision = 0 WHERE id = ?", modelId);
        }
    }

    // ==================================================================
    // helpers
    // ==================================================================

    private String insertAppRoom(String ownerId) {
        String appId = "itcomp-" + Long.toString(System.nanoTime(), 36) + "-" + SEQ.incrementAndGet();
        // active_version_id is set so run submissions pass the base-version presence check and
        // reach the composer validations; rejected submissions never execute, so no version row
        // or preview container is needed.
        jdbc.update("INSERT INTO t_chat_room (id, owner_id, title, agent_ids, room_type, app_template, "
                        + "active_version_id, current_conversation_id, create_time, update_time, deleted) "
                        + "VALUES (?, ?, ?, '[]', 'APP', 'vite-react-ts', ?, ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0)",
                appId, ownerId, "composer 集成测试", "it-v0-" + suffix, appId);
        jdbc.update("INSERT INTO t_app_conversation (id, room_id, user_id, seq_no) VALUES (?, ?, ?, 0)",
                appId, appId, ownerId);
        return appId;
    }

    private String insertSkill(String userId, String name, int enabled) {
        String id = "itcomp-skill-" + Long.toString(System.nanoTime(), 36) + "-" + SEQ.incrementAndGet();
        jdbc.update("INSERT INTO t_skill_package (id, user_id, name, package_path, entry_file, enabled, deleted) "
                + "VALUES (?, ?, ?, ?, 'SKILL.md', ?, 0)", id, userId, name, "/tmp/skills/" + id, enabled);
        return id;
    }

    private String insertMcp(String userId, String name, int enabled) {
        String id = "itcomp-mcp-" + Long.toString(System.nanoTime(), 36) + "-" + SEQ.incrementAndGet();
        jdbc.update("INSERT INTO t_mcp_config (id, user_id, name, config_json, enabled, deleted) "
                + "VALUES (?, ?, ?, '{\"allow\":[\"read_file\"]}'::jsonb, ?, 0)", id, userId, name, enabled);
        return id;
    }

    private static Map<String, Object> runBody(String prompt, List<String> skillIds, List<String> mcpConfigIds,
                                               List<String> attachmentIds) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("prompt", prompt);
        body.put("skillIds", skillIds);
        body.put("mcpConfigIds", mcpConfigIds);
        body.put("attachmentIds", attachmentIds);
        return body;
    }

    private static Map<String, Object> capabilitiesBody(List<String> skillIds, List<String> mcpConfigIds) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("skillIds", skillIds);
        body.put("mcpConfigIds", mcpConfigIds);
        return body;
    }

    private JsonNode submitRun(String appId, String token, Map<String, Object> body) {
        return post("/apps/" + appId + "/runs", token, toJson(body)).json();
    }

    private static String toJson(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (Exception ex) {
            throw new IllegalStateException("failed to serialize test JSON", ex);
        }
    }

    private static List<String> idsOf(JsonNode array) {
        List<String> ids = new ArrayList<>();
        if (array != null && array.isArray()) {
            array.forEach(node -> ids.add(node.asText()));
        }
        return ids;
    }

    private static List<String> stringList(Object value) {
        if (value == null) {
            return List.of();
        }
        try {
            return JSON.readValue(String.valueOf(value), new com.fasterxml.jackson.core.type.TypeReference<List<String>>() {
            });
        } catch (Exception ex) {
            throw new AssertionError("not a JSON string array: " + value, ex);
        }
    }

    private List<String> columnsOf(String table) {
        return jdbc.queryForList("SELECT column_name FROM information_schema.columns WHERE table_name = ?",
                String.class, table);
    }

    private String login(String username, String password) {
        HttpResult result = post("/auth/login", null,
                "{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}");
        assertThat(result.status()).as("login status for %s: %s", username, truncate(result.raw())).isEqualTo(200);
        assertThat(result.json().path("code").asText()).as("login result: %s", truncate(result.raw())).isEqualTo("0");
        return result.json().path("data").path("token").asText();
    }

    private HttpResult get(String path, String token) {
        return send("GET", path, token, null);
    }

    private HttpResult post(String path, String token, String jsonBody) {
        return send("POST", path, token, jsonBody);
    }

    private JsonNode putJson(String path, String token, Map<String, Object> body) {
        return send("PUT", path, token, toJson(body)).json();
    }

    private JsonNode deleteJson(String path, String token) {
        return send("DELETE", path, token, null).json();
    }

    private HttpResult send(String method, String path, String token, String jsonBody) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/hh" + path))
                .timeout(Duration.ofSeconds(30));
        if (token != null) {
            builder.header("satoken", token);
        }
        if (jsonBody != null) {
            builder.header("Content-Type", "application/json");
            builder.method(method, HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8));
        } else {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        }
        return execute(builder.build());
    }

    private HttpResult upload(String appId, String token, String fileName, String contentType, byte[] content) {
        String boundary = "----hhcomposer" + System.nanoTime();
        byte[] head = ("--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"file\"; filename=\"" + fileName + "\"\r\n"
                + "Content-Type: " + contentType + "\r\n\r\n").getBytes(StandardCharsets.UTF_8);
        byte[] tail = ("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8);
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.writeBytes(head);
        body.writeBytes(content);
        body.writeBytes(tail);
        HttpRequest request = HttpRequest.newBuilder(
                        URI.create("http://127.0.0.1:" + port + "/api/hh/apps/" + appId + "/attachments"))
                .timeout(Duration.ofSeconds(30))
                .header("satoken", token)
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray()))
                .build();
        return execute(request);
    }

    private HttpResult getRaw(String path, String tokenHeader) {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/hh" + path))
                .timeout(Duration.ofSeconds(30))
                .GET();
        if (tokenHeader != null) {
            builder.header("satoken", tokenHeader);
        }
        return execute(builder.build());
    }

    private HttpResult execute(HttpRequest request) {
        try {
            HttpResponse<byte[]> response = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
            Map<String, List<String>> headers = new LinkedHashMap<>();
            response.headers().map().forEach((name, values) -> headers.put(name.toLowerCase(), values));
            return new HttpResult(response.statusCode(), response.body(), headers);
        } catch (Exception ex) {
            throw new IllegalStateException(request.method() + " " + request.uri() + " failed: " + ex.getMessage(), ex);
        }
    }

    private Map<String, Object> one(String sql, Object... args) {
        List<Map<String, Object>> rows = jdbc.queryForList(sql, args);
        assertThat(rows).as("expected exactly one row for: %s", sql).hasSize(1);
        return rows.get(0);
    }

    private int count(String sql, Object... args) {
        Integer value = jdbc.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    private static String truncate(String value) {
        if (value == null) {
            return null;
        }
        return value.length() <= 500 ? value : value.substring(0, 500) + "...";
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

    private static byte[] pngBytes() {
        return new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x01, 0x02, 0x03};
    }

    private static byte[] pngBytesOfSize(int size) {
        byte[] bytes = new byte[size];
        byte[] magic = pngBytes();
        System.arraycopy(magic, 0, bytes, 0, magic.length);
        return bytes;
    }

    /** Raw HTTP response; {@link #json()} parses the body lazily as JSON. */
    private record HttpResult(int status, byte[] bytes, Map<String, List<String>> headers) {

        private String raw() {
            return new String(bytes, StandardCharsets.UTF_8);
        }

        private JsonNode json() {
            try {
                return JSON.readTree(raw());
            } catch (Exception ex) {
                throw new AssertionError("response is not JSON (status=" + status + "): " + truncate(raw()), ex);
            }
        }

        private String header(String name) {
            List<String> values = headers.get(name.toLowerCase());
            return values == null || values.isEmpty() ? null : values.get(0);
        }
    }
}
