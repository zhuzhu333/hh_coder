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
import com.hh.ai.config.WorkspaceProperties;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Real HTTP + PostgreSQL + filesystem integration for {@code DELETE /apps/{appId}/versions/{versionId}}
 * (version history deletion + automatic renumbering).
 *
 * <p>Enabled only with {@code HH_DOCKER_TESTS=true} so a plain {@code mvn test} stays hermetic.
 * The test seeds its own user/room/version/template rows and snapshot files directly through
 * {@link JdbcTemplate} (no app creation, no runtime container, no LLM, no preview startup), then
 * drives the real controller/service/mapper/transaction stack over HTTP and verifies rows,
 * snapshot files, template source references and error codes. Cleanup removes only its own rows
 * and directories. {@link AppRecoveryRunner} is mocked so context startup does not touch other
 * rows in the shared dev database.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"hh.app.cleanup-interval=PT12H", "hh.agent.cleanup-interval=PT12H"})
@EnabledIfEnvironmentVariable(named = "HH_DOCKER_TESTS", matches = "true")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AppVersionDeletionIntegrationTest {

    private static final String PASSWORD = "ItPass123!";
    private static final String TPL_REMOVED = "tpl-removed";
    private static final String TPL_MOVED = "tpl-moved";
    private static final String TPL_UNCHANGED = "tpl-unchanged";
    private static final ObjectMapper JSON = new ObjectMapper();

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private WorkspaceProperties workspaceProperties;
    @Autowired
    private AppProperties appProperties;

    @MockitoBean
    private AppRecoveryRunner appRecoveryRunner;

    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .version(HttpClient.Version.HTTP_1_1)
            .build();

    private String suffix;
    private String appId;
    private String userIdA;
    private String userIdB;
    private String usernameA;
    private String usernameB;
    private String tokenA;
    private String tokenB;
    private String v0Id;
    private String v1Id;
    private String v2Id;

    private Path snapshotRoot;
    private Path snapshotDir;
    private Path templateSnapshotDir;

    // ==================================================================
    // lifecycle
    // ==================================================================

    @BeforeAll
    void seedFixtures() throws IOException {
        suffix = Long.toString(System.nanoTime(), 36).toLowerCase(Locale.ROOT);
        appId = "itvd-app-" + suffix;
        userIdA = "itvd-u-a-" + suffix;
        userIdB = "itvd-u-b-" + suffix;
        usernameA = "itvd_a_" + suffix;
        usernameB = "itvd_b_" + suffix;
        v0Id = appId + "-v0";
        v1Id = appId + "-v1";
        v2Id = appId + "-v2";

        jdbc.update("INSERT INTO t_user (id, username, password, role, deleted) VALUES (?, ?, ?, ?, 0)",
                userIdA, usernameA, PASSWORD, "user");
        jdbc.update("INSERT INTO t_user (id, username, password, role, deleted) VALUES (?, ?, ?, ?, 0)",
                userIdB, usernameB, PASSWORD, "user");

        snapshotRoot = appProperties.snapshotRoot(workspaceProperties.basePath());
        snapshotDir = snapshotRoot.resolve(userIdA).resolve(appId);
        templateSnapshotDir = snapshotRoot.resolve("_templates").resolve(userIdA);
        Files.createDirectories(snapshotDir);
        Files.createDirectories(templateSnapshotDir);
        Files.writeString(snapshotDir.resolve("v0.tar.gz"), "snapshot-v0");
        Files.writeString(snapshotDir.resolve("v1.tar.gz"), "snapshot-v1");
        Files.writeString(snapshotDir.resolve("v2.tar.gz"), "snapshot-v2");
        Files.writeString(templateSnapshotDir.resolve(TPL_REMOVED + ".tar.gz"), "template-copy-removed");

        // Room with active version v2 (so v0 and v1 are deletable).
        jdbc.update("INSERT INTO t_chat_room (id, owner_id, title, agent_ids, room_type, app_template, "
                        + "active_version_id, deleted) VALUES (?, ?, ?, '[]'::jsonb, 'APP', NULL, ?, 0)",
                appId, userIdA, "ITVD 版本删除集成测试", v2Id);

        insertVersion(v0Id, 0, null);
        insertVersion(v1Id, 1, v0Id);
        insertVersion(v2Id, 2, v1Id);

        insertTemplate(TPL_REMOVED, v1Id, 1);
        insertTemplate(TPL_MOVED, v2Id, 2);
        insertTemplate(TPL_UNCHANGED, v0Id, 0);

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
        try {
            jdbc.update("DELETE FROM t_app_run WHERE room_id = ?", appId);
            jdbc.update("DELETE FROM t_app_template WHERE user_id IN (?, ?)", userIdA, userIdB);
            jdbc.update("DELETE FROM t_app_version WHERE room_id = ?", appId);
            jdbc.update("DELETE FROM t_chat_room WHERE id = ?", appId);
            jdbc.update("DELETE FROM t_user WHERE id IN (?, ?)", userIdA, userIdB);
        } catch (RuntimeException ex) {
            System.err.println("[AppVersionDeletionIntegrationTest] DB cleanup issue: " + ex.getMessage());
        }
        deleteRecursively(snapshotRoot == null ? null : snapshotRoot.resolve(userIdA));
        deleteRecursively(snapshotRoot == null ? null : snapshotRoot.resolve(userIdB));
        deleteRecursively(snapshotRoot == null ? null : snapshotRoot.resolve("_templates").resolve(userIdA));
        deleteRecursively(snapshotRoot == null ? null : snapshotRoot.resolve("_templates").resolve(userIdB));
        deleteRecursively(workspaceProperties.basePath().resolve(userIdA));
        deleteRecursively(workspaceProperties.basePath().resolve(userIdB));
    }

    // ==================================================================
    // HTTP flow
    // ==================================================================

    @Test
    void deleteVersionEndpointRenumbersRealDatabaseAndSnapshots() throws Exception {
        // --- guards before any successful deletion ---
        // Active version (v2) cannot be deleted.
        assertError(delete("/apps/" + appId + "/versions/" + v2Id, tokenA), "A020014");

        // Unknown / already-foreign version.
        assertError(delete("/apps/" + appId + "/versions/" + appId + "-missing", tokenA), "A020005");

        // Cross-user request is rejected as app-not-found.
        assertError(delete("/apps/" + appId + "/versions/" + v1Id, tokenB), "A020004");

        // Active run blocks deletion and leaves everything untouched.
        String runId = appId + "-run";
        jdbc.update("INSERT INTO t_app_run (id, room_id, user_id, prompt, status) VALUES (?, ?, ?, ?, 'RUNNING')",
                runId, appId, userIdA, "构建应用");
        try {
            assertError(delete("/apps/" + appId + "/versions/" + v1Id, tokenA), "A020001");
        } finally {
            jdbc.update("DELETE FROM t_app_run WHERE id = ?", runId);
        }
        assertVersionRows(
                row(v0Id, 0, null, userIdA + "/" + appId + "/v0.tar.gz"),
                row(v1Id, 1, v0Id, userIdA + "/" + appId + "/v1.tar.gz"),
                row(v2Id, 2, v1Id, userIdA + "/" + appId + "/v2.tar.gz"));
        assertThat(snapshotDirNames()).containsExactly("v0.tar.gz", "v1.tar.gz", "v2.tar.gz");
        assertThat(activeVersionIdInDb()).isEqualTo(v2Id);

        // --- delete the middle version v1: v0 stays 0, v2 becomes 1 and the active number changes ---
        HttpResult deleteMiddle = delete("/apps/" + appId + "/versions/" + v1Id, tokenA);
        assertThat(deleteMiddle.status()).as("delete middle status body=%s", truncate(deleteMiddle.body())).isEqualTo(200);
        JsonNode middleBody = json(deleteMiddle);
        assertThat(middleBody.path("code").asText()).as("delete middle body=%s", truncate(deleteMiddle.body())).isEqualTo("0");
        JsonNode data = middleBody.path("data");
        assertThat(data.path("deletedVersionId").asText()).isEqualTo(v1Id);
        assertThat(data.path("deletedVersionNo").asInt()).isEqualTo(1);
        assertThat(data.path("activeVersionId").asText()).isEqualTo(v2Id);
        assertThat(data.path("activeVersionNo").asInt()).isEqualTo(1);
        JsonNode versions = data.path("versions");
        assertThat(versions.isArray()).isTrue();
        assertThat(versions.size()).isEqualTo(2);
        assertThat(versions.get(0).path("id").asText()).isEqualTo(v0Id);
        assertThat(versions.get(0).path("versionNo").asInt()).isZero();
        assertThat(versions.get(0).path("active").asBoolean()).isFalse();
        assertThat(versions.get(0).path("parentVersionId").isNull()).isTrue();
        assertThat(versions.get(1).path("id").asText()).isEqualTo(v2Id);
        assertThat(versions.get(1).path("versionNo").asInt()).isEqualTo(1);
        assertThat(versions.get(1).path("active").asBoolean()).isTrue();
        assertThat(versions.get(1).path("parentVersionId").asText()).isEqualTo(v0Id);

        // DB: v1 row gone; v2 renumbered 2 -> 1, snapshot path renamed, parent lifted v1 -> v0.
        assertVersionRows(
                row(v0Id, 0, null, userIdA + "/" + appId + "/v0.tar.gz"),
                row(v2Id, 1, v0Id, userIdA + "/" + appId + "/v1.tar.gz"));
        assertThat(activeVersionIdInDb()).as("active_version_id must not change").isEqualTo(v2Id);

        // Files: active v2 content moved to v1.tar.gz; deleted v1 and old v2 names gone; no temp files.
        assertThat(snapshotDirNames()).containsExactly("v0.tar.gz", "v1.tar.gz");
        assertThat(Files.readString(snapshotDir.resolve("v0.tar.gz"))).isEqualTo("snapshot-v0");
        assertThat(Files.readString(snapshotDir.resolve("v1.tar.gz"))).isEqualTo("snapshot-v2");
        assertThat(snapshotDir.resolve("v2.tar.gz")).doesNotExist();

        // Templates: removed source cleared, surviving source renumbered, other source unchanged;
        // the independent template snapshot copy is untouched.
        Map<String, Object> removed = templateRow(TPL_REMOVED);
        assertThat(removed.get("source_version_id")).isNull();
        assertThat(removed.get("source_version_no")).isNull();
        Map<String, Object> moved = templateRow(TPL_MOVED);
        assertThat(moved.get("source_version_id")).isEqualTo(v2Id);
        assertThat(moved.get("source_version_no")).isEqualTo(1);
        Map<String, Object> unchanged = templateRow(TPL_UNCHANGED);
        assertThat(unchanged.get("source_version_no")).isEqualTo(0);
        assertThat(templateSnapshotDir.resolve(TPL_REMOVED + ".tar.gz")).exists().hasContent("template-copy-removed");

        // The renumbered list is also what GET /versions now returns.
        HttpResult listAfterMiddle = get("/apps/" + appId + "/versions", tokenA);
        assertThat(listAfterMiddle.status()).isEqualTo(200);
        JsonNode listBody = json(listAfterMiddle);
        assertThat(listBody.path("code").asText()).isEqualTo("0");
        JsonNode listed = listBody.path("data");
        assertThat(listed.size()).isEqualTo(2);
        assertThat(listed.get(0).path("id").asText()).isEqualTo(v0Id);
        assertThat(listed.get(0).path("versionNo").asInt()).isZero();
        assertThat(listed.get(0).path("active").asBoolean()).isFalse();
        assertThat(listed.get(1).path("id").asText()).isEqualTo(v2Id);
        assertThat(listed.get(1).path("versionNo").asInt()).isEqualTo(1);
        assertThat(listed.get(1).path("active").asBoolean()).isTrue();

        // Deleting the already-deleted version again reports version-not-found.
        assertError(delete("/apps/" + appId + "/versions/" + v1Id, tokenA), "A020005");

        // --- delete the first version v0: the active v2 becomes version 0 and its file v0.tar.gz ---
        HttpResult deleteFirst = delete("/apps/" + appId + "/versions/" + v0Id, tokenA);
        assertThat(deleteFirst.status()).as("delete first status body=%s", truncate(deleteFirst.body())).isEqualTo(200);
        JsonNode firstBody = json(deleteFirst);
        assertThat(firstBody.path("code").asText()).as("delete first body=%s", truncate(deleteFirst.body())).isEqualTo("0");
        JsonNode firstData = firstBody.path("data");
        assertThat(firstData.path("deletedVersionId").asText()).isEqualTo(v0Id);
        assertThat(firstData.path("deletedVersionNo").asInt()).isZero();
        assertThat(firstData.path("activeVersionId").asText()).isEqualTo(v2Id);
        assertThat(firstData.path("activeVersionNo").asInt()).isZero();
        JsonNode remaining = firstData.path("versions");
        assertThat(remaining.size()).isEqualTo(1);
        assertThat(remaining.get(0).path("id").asText()).isEqualTo(v2Id);
        assertThat(remaining.get(0).path("versionNo").asInt()).isZero();
        assertThat(remaining.get(0).path("active").asBoolean()).isTrue();
        assertThat(remaining.get(0).path("parentVersionId").isNull()).isTrue();

        // DB: single row v2 at version_no 0, snapshot path v0.tar.gz, parent lifted to null.
        assertVersionRows(row(v2Id, 0, null, userIdA + "/" + appId + "/v0.tar.gz"));
        assertThat(activeVersionIdInDb()).isEqualTo(v2Id);
        // Files: only v0.tar.gz remains and it carries the active v2 snapshot content.
        assertThat(snapshotDirNames()).containsExactly("v0.tar.gz");
        assertThat(Files.readString(snapshotDir.resolve("v0.tar.gz"))).isEqualTo("snapshot-v2");
        assertThat(snapshotDir.resolve("v1.tar.gz")).doesNotExist();
        assertThat(snapshotDir.resolve("v2.tar.gz")).doesNotExist();

        // Templates: v2 source moved to 0, deleted v0 source cleared, removed template stays cleared.
        assertThat(templateRow(TPL_MOVED).get("source_version_no")).isEqualTo(0);
        assertThat(templateRow(TPL_UNCHANGED).get("source_version_id")).isNull();
        assertThat(templateRow(TPL_UNCHANGED).get("source_version_no")).isNull();
        assertThat(templateRow(TPL_REMOVED).get("source_version_id")).isNull();
        assertThat(templateSnapshotDir.resolve(TPL_REMOVED + ".tar.gz")).exists();

        // The only remaining version is active: deleting it is rejected and nothing changes.
        assertError(delete("/apps/" + appId + "/versions/" + v2Id, tokenA), "A020014");
        assertVersionRows(row(v2Id, 0, null, userIdA + "/" + appId + "/v0.tar.gz"));
        assertThat(snapshotDirNames()).containsExactly("v0.tar.gz");
        assertThat(Files.readString(snapshotDir.resolve("v0.tar.gz"))).isEqualTo("snapshot-v2");
    }

    // ==================================================================
    // fixtures
    // ==================================================================

    private void insertVersion(String id, int versionNo, String parentVersionId) {
        jdbc.update("INSERT INTO t_app_version (id, room_id, version_no, parent_version_id, summary, "
                        + "snapshot_path, tree_hash, file_count, size_bytes) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, appId, versionNo, parentVersionId, "ITVD summary " + versionNo,
                userIdA + "/" + appId + "/v" + versionNo + ".tar.gz", "itvd-hash-" + versionNo, versionNo + 1,
                1024L * (versionNo + 1));
    }

    private void insertTemplate(String templateId, String sourceVersionId, int sourceVersionNo) {
        String fullId = appId + "-" + templateId;
        jdbc.update("INSERT INTO t_app_template (id, user_id, name, source_app_id, source_app_name, "
                        + "source_version_id, source_version_no, snapshot_path, tree_hash, file_count, size_bytes) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                fullId, userIdA, "ITVD " + templateId, appId, "ITVD 版本删除集成测试",
                sourceVersionId, sourceVersionNo, "_templates/" + userIdA + "/" + fullId + ".tar.gz",
                "itvd-tpl-hash", 1, 10L);
    }

    private Map<String, Object> templateRow(String templateId) {
        return jdbc.queryForMap("SELECT source_version_id, source_version_no FROM t_app_template WHERE id = ?",
                appId + "-" + templateId);
    }

    private String activeVersionIdInDb() {
        return jdbc.queryForObject("SELECT active_version_id FROM t_chat_room WHERE id = ?", String.class, appId);
    }

    private record ExpectedVersion(String id, int versionNo, String parentVersionId, String snapshotPath) {
    }

    private static ExpectedVersion row(String id, int versionNo, String parentVersionId, String snapshotPath) {
        return new ExpectedVersion(id, versionNo, parentVersionId, snapshotPath);
    }

    private void assertVersionRows(ExpectedVersion... expected) {
        List<Map<String, Object>> rows = jdbc.queryForList(
                "SELECT id, version_no, parent_version_id, snapshot_path FROM t_app_version "
                        + "WHERE room_id = ? ORDER BY version_no ASC", appId);
        assertThat(rows).hasSize(expected.length);
        for (int index = 0; index < expected.length; index++) {
            ExpectedVersion expectedRow = expected[index];
            Map<String, Object> actual = rows.get(index);
            assertThat(actual.get("id")).as("row %d id", index).isEqualTo(expectedRow.id());
            assertThat(actual.get("version_no")).as("row %d version_no", index).isEqualTo(expectedRow.versionNo());
            assertThat(actual.get("parent_version_id")).as("row %d parent_version_id", index)
                    .isEqualTo(expectedRow.parentVersionId());
            assertThat(actual.get("snapshot_path")).as("row %d snapshot_path", index)
                    .isEqualTo(expectedRow.snapshotPath());
        }
    }

    private List<String> snapshotDirNames() throws IOException {
        if (!Files.isDirectory(snapshotDir)) {
            return List.of();
        }
        try (Stream<Path> children = Files.list(snapshotDir)) {
            return children.map(path -> path.getFileName().toString()).sorted().toList();
        }
    }

    // ==================================================================
    // HTTP / JSON / login helpers
    // ==================================================================

    private String login(String username, String password) {
        HttpResult result = post("/auth/login", null,
                "{\"username\":\"" + username + "\",\"password\":\"" + password + "\"}");
        assertThat(result.status()).as("login status for %s: %s", username, truncate(result.body())).isEqualTo(200);
        JsonNode body = json(result);
        assertThat(body.path("code").asText()).as("login result: %s", truncate(result.body())).isEqualTo("0");
        return body.path("data").path("token").asText();
    }

    private void assertError(HttpResult result, String expectedCode) {
        assertThat(result.status()).as("error HTTP status body=%s", truncate(result.body())).isEqualTo(200);
        JsonNode body = json(result);
        assertThat(body.path("code").asText()).as("expected error %s but body=%s", expectedCode, truncate(result.body()))
                .isEqualTo(expectedCode);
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
                .timeout(Duration.ofSeconds(60));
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
            return new HttpResult(response.statusCode(), response.body());
        } catch (Exception ex) {
            throw new IllegalStateException(method + " " + path + " failed: " + ex.getMessage(), ex);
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

    private record HttpResult(int status, String body) {
    }
}
