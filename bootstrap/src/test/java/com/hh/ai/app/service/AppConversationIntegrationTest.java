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
import java.sql.Timestamp;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Lightweight real-DB/real-HTTP integration for build conversations: Spring Boot context +
 * real PostgreSQL + real Redis + Sa-Token login over HTTP. APP rooms are inserted directly via
 * JDBC (no preview container / no agent run), so this runs without the Docker runtime image.
 *
 * <p>Enabled only with {@code HH_DOCKER_TESTS=true}. Uses unique test users/app ids and cleans
 * up only its own rows and workspace/snapshot directories.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"hh.app.cleanup-interval=PT12H"})
@EnabledIfEnvironmentVariable(named = "HH_DOCKER_TESTS", matches = "true")
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AppConversationIntegrationTest {

    private static final String PASSWORD = "ItPass123!";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final AtomicInteger APP_SEQ = new AtomicInteger();
    private static final AtomicInteger MESSAGE_SEQ = new AtomicInteger();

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

    @BeforeAll
    void prepareUsers() {
        suffix = Long.toString(System.nanoTime(), 36);
        usernameA = "itconv_a_" + suffix;
        usernameB = "itconv_b_" + suffix;
        userAId = "itconv-a-" + suffix;
        userBId = "itconv-b-" + suffix;
        jdbc.update("INSERT INTO t_user (id, username, password, role, deleted) VALUES (?, ?, ?, ?, 0)",
                userAId, usernameA, PASSWORD, "user");
        jdbc.update("INSERT INTO t_user (id, username, password, role, deleted) VALUES (?, ?, ?, ?, 0)",
                userBId, usernameB, PASSWORD, "user");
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
            jdbc.update("DELETE FROM t_app_conversation WHERE room_id IN (SELECT id FROM t_chat_room WHERE owner_id IN (?, ?))",
                    userAId, userBId);
            jdbc.update("DELETE FROM t_chat_message WHERE room_id IN (SELECT id FROM t_chat_room WHERE owner_id IN (?, ?))",
                    userAId, userBId);
            jdbc.update("DELETE FROM t_chat_room WHERE owner_id IN (?, ?)", userAId, userBId);
            jdbc.update("DELETE FROM t_agent WHERE user_id IN (?, ?)", userAId, userBId);
            jdbc.update("DELETE FROM t_model_config WHERE user_id IN (?, ?)", userAId, userBId);
            jdbc.update("DELETE FROM t_user WHERE id IN (?, ?)", userAId, userBId);
        } catch (RuntimeException ex) {
            System.err.println("[AppConversationIntegrationTest] DB cleanup issue: " + ex.getMessage());
        }
        deleteRecursively(workspaceProperties.basePath().resolve(userAId));
        deleteRecursively(workspaceProperties.basePath().resolve(userBId));
        deleteRecursively(appProperties.snapshotRoot(workspaceProperties.basePath()).resolve(userAId));
        deleteRecursively(appProperties.snapshotRoot(workspaceProperties.basePath()).resolve(userBId));
    }

    // ==================================================================
    // legacy rooms / default conversation compatibility
    // ==================================================================

    @Test
    void legacyRoomWithoutConversationRowSynthesizesDefaultAndFiltersMessagesOverHttp() {
        String appId = insertAppRoom(userAId, null, false);
        long base = System.currentTimeMillis() - 60_000L;
        insertMessage(appId, null, "USER", "旧会话第一条需求", base);
        insertMessage(appId, null, "AGENT", "旧会话回复", base + 1_000L);
        insertMessage(appId, appId, "USER", "已回填会话 id 的旧消息", base + 2_000L);

        JsonNode conversations = json(get("/apps/" + appId + "/conversations", tokenA));
        assertThat(conversations.path("code").asText()).isEqualTo("0");
        assertThat(conversations.path("data")).hasSize(1);
        JsonNode defaultConversation = conversations.path("data").get(0);
        assertThat(defaultConversation.path("id").asText()).isEqualTo(appId);
        assertThat(defaultConversation.path("seqNo").asInt()).isZero();
        assertThat(defaultConversation.path("title").asText()).isEqualTo("旧会话第一条需求");
        assertThat(defaultConversation.path("current").asBoolean()).isTrue();
        assertThat(defaultConversation.path("messageCount").asInt()).isEqualTo(3);
        // listing a legacy room must not materialize rows or rewrite the room pointer
        assertThat(count("SELECT count(*) FROM t_app_conversation WHERE room_id = ?", appId)).isZero();
        assertThat(one("SELECT current_conversation_id FROM t_chat_room WHERE id = ?", appId)
                .get("current_conversation_id")).isNull();

        JsonNode messages = json(get("/apps/" + appId + "/messages", tokenA));
        assertThat(messages.path("code").asText()).isEqualTo("0");
        assertThat(messages.path("data")).hasSize(3);
        assertThat(messages.path("data").get(0).path("content").asText()).isEqualTo("旧会话第一条需求");
        assertThat(messages.path("data").get(0).path("conversationId").isNull()).isTrue();
        assertThat(messages.path("data").get(1).path("content").asText()).isEqualTo("旧会话回复");
        assertThat(messages.path("data").get(2).path("content").asText()).isEqualTo("已回填会话 id 的旧消息");
        assertThat(messages.path("data").get(2).path("conversationId").asText()).isEqualTo(appId);

        JsonNode detail = json(get("/apps/" + appId, tokenA));
        assertThat(detail.path("data").path("currentConversationId").asText()).isEqualTo(appId);
    }

    @Test
    void createAndSwitchConversationsPersistRowsAndIsolateMessagesOverHttp() {
        String appId = insertAppRoom(userAId, null, false);
        long base = System.currentTimeMillis() - 60_000L;
        insertMessage(appId, null, "USER", "初始需求", base);

        // --- create: default row is backfilled, new conversation becomes current ---
        JsonNode created = json(post("/apps/" + appId + "/conversations", tokenA, null));
        assertThat(created.path("code").asText()).isEqualTo("0");
        JsonNode createdList = created.path("data");
        assertThat(createdList).hasSize(2);
        assertThat(createdList.get(0).path("id").asText()).isEqualTo(appId);
        assertThat(createdList.get(0).path("seqNo").asInt()).isZero();
        assertThat(createdList.get(0).path("title").asText()).isEqualTo("初始需求");
        assertThat(createdList.get(0).path("current").asBoolean()).isFalse();
        assertThat(createdList.get(0).path("messageCount").asInt()).isEqualTo(1);
        String c1Id = appId + "-c1";
        assertThat(createdList.get(1).path("id").asText()).isEqualTo(c1Id);
        assertThat(createdList.get(1).path("seqNo").asInt()).isEqualTo(1);
        assertThat(createdList.get(1).path("title").asText()).isEqualTo("新会话 1");
        assertThat(createdList.get(1).path("current").asBoolean()).isTrue();
        assertThat(createdList.get(1).path("messageCount").asInt()).isZero();

        assertThat(count("SELECT count(*) FROM t_app_conversation WHERE room_id = ?", appId)).isEqualTo(2);
        assertThat(one("SELECT id, seq_no, user_id FROM t_app_conversation WHERE id = ?", appId).get("seq_no"))
                .isEqualTo(0);
        assertThat(one("SELECT id, seq_no, user_id FROM t_app_conversation WHERE id = ?", c1Id).get("user_id"))
                .isEqualTo(userAId);
        assertThat(one("SELECT current_conversation_id FROM t_chat_room WHERE id = ?", appId)
                .get("current_conversation_id")).isEqualTo(c1Id);
        assertThat(json(get("/apps/" + appId, tokenA)).path("data").path("currentConversationId").asText())
                .isEqualTo(c1Id);

        // ----- the new conversation starts empty: the default history is not shown -----
        assertThat(json(get("/apps/" + appId + "/messages", tokenA)).path("data")).isEmpty();

        // messages persisted in the new conversation stay isolated from the default one
        insertMessage(appId, c1Id, "USER", "新会话里的修改需求", base + 10_000L);
        insertMessage(appId, c1Id, "AGENT", "新会话里的完成回复", base + 11_000L);
        JsonNode c1Messages = json(get("/apps/" + appId + "/messages", tokenA));
        assertThat(c1Messages.path("data")).hasSize(2);
        assertThat(c1Messages.path("data").get(0).path("content").asText()).isEqualTo("新会话里的修改需求");
        assertThat(c1Messages.path("data").get(0).path("conversationId").asText()).isEqualTo(c1Id);
        assertThat(c1Messages.path("data").get(1).path("content").asText()).isEqualTo("新会话里的完成回复");
        assertThat(c1Messages.path("data").get(1).path("conversationId").asText()).isEqualTo(c1Id);

        JsonNode afterC1 = json(get("/apps/" + appId + "/conversations", tokenA));
        assertThat(afterC1.path("data").get(1).path("title").asText()).isEqualTo("新会话里的修改需求");
        assertThat(afterC1.path("data").get(1).path("messageCount").asInt()).isEqualTo(2);
        assertThat(afterC1.path("data").get(0).path("messageCount").asInt()).isEqualTo(1);

        // --- second new conversation continues the sequence and hides c1 messages ---
        JsonNode second = json(post("/apps/" + appId + "/conversations", tokenA, null));
        assertThat(second.path("code").asText()).isEqualTo("0");
        assertThat(second.path("data")).hasSize(3);
        String c2Id = appId + "-c2";
        assertThat(second.path("data").get(2).path("id").asText()).isEqualTo(c2Id);
        assertThat(second.path("data").get(2).path("seqNo").asInt()).isEqualTo(2);
        assertThat(second.path("data").get(2).path("current").asBoolean()).isTrue();
        assertThat(one("SELECT current_conversation_id FROM t_chat_room WHERE id = ?", appId)
                .get("current_conversation_id")).isEqualTo(c2Id);
        assertThat(json(get("/apps/" + appId + "/messages", tokenA)).path("data")).isEmpty();

        // --- switch back to c1: its history returns, c2 stays empty ---
        JsonNode activatedC1 = json(post("/apps/" + appId + "/conversations/" + c1Id + "/activate", tokenA, null));
        assertThat(activatedC1.path("code").asText()).isEqualTo("0");
        assertThat(activatedC1.path("data")).hasSize(3);
        assertThat(activatedC1.path("data").get(1).path("id").asText()).isEqualTo(c1Id);
        assertThat(activatedC1.path("data").get(1).path("current").asBoolean()).isTrue();
        assertThat(activatedC1.path("data").get(2).path("current").asBoolean()).isFalse();
        assertThat(one("SELECT current_conversation_id FROM t_chat_room WHERE id = ?", appId)
                .get("current_conversation_id")).isEqualTo(c1Id);
        JsonNode c1Again = json(get("/apps/" + appId + "/messages", tokenA));
        assertThat(c1Again.path("data")).hasSize(2);
        assertThat(c1Again.path("data").get(0).path("content").asText()).isEqualTo("新会话里的修改需求");

        // --- switch back to the default conversation: only the default history returns ---
        JsonNode activatedDefault = json(post("/apps/" + appId + "/conversations/" + appId + "/activate", tokenA, null));
        assertThat(activatedDefault.path("code").asText()).isEqualTo("0");
        assertThat(activatedDefault.path("data").get(0).path("current").asBoolean()).isTrue();
        assertThat(activatedDefault.path("data").get(1).path("current").asBoolean()).isFalse();
        assertThat(one("SELECT current_conversation_id FROM t_chat_room WHERE id = ?", appId)
                .get("current_conversation_id")).isEqualTo(appId);
        JsonNode defaultAgain = json(get("/apps/" + appId + "/messages", tokenA));
        assertThat(defaultAgain.path("data")).hasSize(1);
        assertThat(defaultAgain.path("data").get(0).path("content").asText()).isEqualTo("初始需求");

        // --- activating the already-current conversation is an idempotent success ---
        JsonNode idempotent = json(post("/apps/" + appId + "/conversations/" + appId + "/activate", tokenA, null));
        assertThat(idempotent.path("code").asText()).isEqualTo("0");
        assertThat(idempotent.path("data").get(0).path("current").asBoolean()).isTrue();
        assertThat(one("SELECT current_conversation_id FROM t_chat_room WHERE id = ?", appId)
                .get("current_conversation_id")).isEqualTo(appId);
    }

    // ==================================================================
    // validation / guards / ownership
    // ==================================================================

    @Test
    void activateRejectsUnknownAndForeignConversationsWithA020015() {
        String appA = insertAppRoom(userAId, null, true);
        String appB = insertAppRoom(userBId, null, true);
        String foreignConversationId = appB + "-c1";
        jdbc.update("INSERT INTO t_app_conversation (id, room_id, user_id, seq_no) VALUES (?, ?, ?, 1)",
                foreignConversationId, appB, userBId);

        JsonNode missing = json(post("/apps/" + appA + "/conversations/does-not-exist/activate", tokenA, null));
        assertThat(missing.path("code").asText()).isEqualTo(AppErrorCode.APP_CONVERSATION_NOT_FOUND.code());
        assertThat(missing.path("message").asText()).isEqualTo("会话不存在");

        JsonNode foreign = json(post("/apps/" + appA + "/conversations/" + foreignConversationId + "/activate",
                tokenA, null));
        assertThat(foreign.path("code").asText()).isEqualTo(AppErrorCode.APP_CONVERSATION_NOT_FOUND.code());
        assertThat(foreign.path("message").asText()).isEqualTo("会话不存在");

        // failed switches never move the pointer or create rows
        assertThat(one("SELECT current_conversation_id FROM t_chat_room WHERE id = ?", appA)
                .get("current_conversation_id")).isEqualTo(appA);
        assertThat(count("SELECT count(*) FROM t_app_conversation WHERE room_id = ?", appA)).isEqualTo(1);
    }

    @Test
    void conversationEndpointsAreOwnershipScopedToTheCurrentUser() {
        String appA = insertAppRoom(userAId, null, true);
        insertMessage(appA, appA, "USER", "只属于 A 的需求", System.currentTimeMillis() - 5_000L);

        for (String path : new String[]{
                "/apps/" + appA + "/conversations",
                "/apps/" + appA + "/messages",
                "/apps/" + appA}) {
            JsonNode body = json(get(path, tokenB));
            assertThat(body.path("code").asText()).as("GET %s", path)
                    .isEqualTo(AppErrorCode.APP_NOT_FOUND.code());
            assertThat(body.path("message").asText()).isEqualTo("应用不存在或无权访问");
        }
        JsonNode foreignCreate = json(post("/apps/" + appA + "/conversations", tokenB, null));
        assertThat(foreignCreate.path("code").asText()).isEqualTo(AppErrorCode.APP_NOT_FOUND.code());
        JsonNode foreignActivate = json(post("/apps/" + appA + "/conversations/" + appA + "/activate", tokenB, null));
        assertThat(foreignActivate.path("code").asText()).isEqualTo(AppErrorCode.APP_NOT_FOUND.code());

        // user B's attempts changed nothing for app A
        assertThat(count("SELECT count(*) FROM t_app_conversation WHERE room_id = ?", appA)).isEqualTo(1);
        assertThat(one("SELECT current_conversation_id FROM t_chat_room WHERE id = ?", appA)
                .get("current_conversation_id")).isEqualTo(appA);
        assertThat(json(get("/apps/" + appA + "/conversations", tokenA)).path("data")).hasSize(1);
    }

    @Test
    void activeRunRejectsConversationCreateAndActivateWithA020001() {
        String appA = insertAppRoom(userAId, null, true);
        String runId = "itconv-run-" + suffix + "-" + APP_SEQ.incrementAndGet();
        jdbc.update("INSERT INTO t_app_run (id, room_id, user_id, prompt, status, phase, create_time, updated_time) "
                        + "VALUES (?, ?, ?, ?, 'QUEUED', 'QUEUED', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
                runId, appA, userAId, "正在运行的需求");
        try {
            JsonNode create = json(post("/apps/" + appA + "/conversations", tokenA, null));
            assertThat(create.path("code").asText()).isEqualTo(AppErrorCode.APP_RUN_BUSY.code());
            assertThat(create.path("message").asText()).contains("构建中");

            JsonNode activate = json(post("/apps/" + appA + "/conversations/" + appA + "/activate", tokenA, null));
            assertThat(activate.path("code").asText()).isEqualTo(AppErrorCode.APP_RUN_BUSY.code());

            // rejected operations leave conversations and the room pointer untouched
            assertThat(count("SELECT count(*) FROM t_app_conversation WHERE room_id = ?", appA)).isEqualTo(1);
            assertThat(one("SELECT current_conversation_id FROM t_chat_room WHERE id = ?", appA)
                    .get("current_conversation_id")).isEqualTo(appA);
            // listing conversations is read-only and stays available during a run
            JsonNode list = json(get("/apps/" + appA + "/conversations", tokenA));
            assertThat(list.path("code").asText()).isEqualTo("0");
            assertThat(list.path("data")).hasSize(1);
        } finally {
            jdbc.update("DELETE FROM t_app_run WHERE id = ?", runId);
        }
    }

    @Test
    void deleteConversationRemovesItsMessagesAndKeepsNewIdsMonotonicOverHttp() {
        String appA = insertAppRoom(userAId, null, true);
        long base = System.currentTimeMillis() - 30_000L;
        insertMessage(appA, appA, "USER", "默认会话需求", base);
        JsonNode created = json(post("/apps/" + appA + "/conversations", tokenA, null));
        assertThat(created.path("code").asText()).isEqualTo("0");
        String c1Id = appA + "-c1";
        insertMessage(appA, c1Id, "USER", "要删除的会话需求", base + 1_000L);
        insertMessage(appA, c1Id, "AGENT", "要删除的会话回复", base + 2_000L);
        // The deleted conversation still owns a historical run; new ids must not reuse c1.
        jdbc.update("INSERT INTO t_app_run (id, room_id, user_id, prompt, conversation_id, status, phase, "
                        + "create_time, updated_time) VALUES (?, ?, ?, ?, ?, 'SUCCEEDED', 'DONE', "
                        + "CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
                "itconv-run-" + suffix + "-" + APP_SEQ.incrementAndGet(), appA, userAId,
                "历史运行", c1Id);

        JsonNode deleted = json(delete("/apps/" + appA + "/conversations/" + c1Id, tokenA));
        assertThat(deleted.path("code").asText()).isEqualTo("0");
        JsonNode list = deleted.path("data");
        assertThat(list).hasSize(1);
        assertThat(list.get(0).path("id").asText()).isEqualTo(appA);
        assertThat(list.get(0).path("current").asBoolean()).isTrue();
        assertThat(count("SELECT count(*) FROM t_app_conversation WHERE room_id = ?", appA)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM t_chat_message WHERE room_id = ? AND conversation_id = ?",
                appA, c1Id)).isZero();
        assertThat(count("SELECT count(*) FROM t_chat_message WHERE room_id = ?", appA)).isEqualTo(1);
        assertThat(one("SELECT current_conversation_id FROM t_chat_room WHERE id = ?", appA)
                .get("current_conversation_id")).isEqualTo(appA);
        JsonNode defaultMessages = json(get("/apps/" + appA + "/messages", tokenA));
        assertThat(defaultMessages.path("data")).hasSize(1);
        assertThat(defaultMessages.path("data").get(0).path("content").asText()).isEqualTo("默认会话需求");

        // default conversation deletion is rejected
        JsonNode defaultDelete = json(delete("/apps/" + appA + "/conversations/" + appA, tokenA));
        assertThat(defaultDelete.path("code").asText()).isEqualTo(AppErrorCode.APP_CONVERSATION_DEFAULT_UNDELETABLE.code());
        assertThat(defaultDelete.path("message").asText()).isEqualTo("默认会话不可删除");
        // unknown conversation / foreign user
        JsonNode missing = json(delete("/apps/" + appA + "/conversations/does-not-exist", tokenA));
        assertThat(missing.path("code").asText()).isEqualTo(AppErrorCode.APP_CONVERSATION_NOT_FOUND.code());
        JsonNode foreign = json(delete("/apps/" + appA + "/conversations/" + c1Id, tokenB));
        assertThat(foreign.path("code").asText()).isEqualTo(AppErrorCode.APP_NOT_FOUND.code());
        JsonNode foreignDefault = json(delete("/apps/" + appA + "/conversations/" + appA, tokenB));
        assertThat(foreignDefault.path("code").asText()).isEqualTo(AppErrorCode.APP_NOT_FOUND.code());

        // a new conversation continues after the deleted run's sequence number
        JsonNode next = json(post("/apps/" + appA + "/conversations", tokenA, null));
        assertThat(next.path("code").asText()).isEqualTo("0");
        JsonNode nextList = next.path("data");
        assertThat(nextList).hasSize(2);
        assertThat(nextList.get(1).path("id").asText()).isEqualTo(appA + "-c2");
        assertThat(nextList.get(1).path("seqNo").asInt()).isEqualTo(2);
        assertThat(nextList.get(1).path("current").asBoolean()).isTrue();
    }

    // ==================================================================
    // deletion cleanup
    // ==================================================================

    @Test
    void deleteAppRemovesConversationRowsMessagesAndMarksTheRoomDeleted() {
        String appA = insertAppRoom(userAId, null, true);
        // c1 created over HTTP, with a message in each conversation
        JsonNode created = json(post("/apps/" + appA + "/conversations", tokenA, null));
        assertThat(created.path("data")).hasSize(2);
        String c1Id = appA + "-c1";
        insertMessage(appA, appA, "USER", "默认会话消息", System.currentTimeMillis() - 6_000L);
        insertMessage(appA, c1Id, "USER", "新会话消息", System.currentTimeMillis() - 5_000L);
        assertThat(count("SELECT count(*) FROM t_app_conversation WHERE room_id = ?", appA)).isEqualTo(2);

        JsonNode deleted = json(delete("/apps/" + appA, tokenA));

        assertThat(deleted.path("code").asText()).isEqualTo("0");
        // t_app_conversation rows and messages are physically removed
        assertThat(count("SELECT count(*) FROM t_app_conversation WHERE room_id = ?", appA)).isZero();
        assertThat(count("SELECT count(*) FROM t_chat_message WHERE room_id = ?", appA)).isZero();
        // the room uses logical deletion (@TableLogic): it disappears from APIs and is marked deleted
        assertThat(count("SELECT count(*) FROM t_chat_room WHERE id = ? AND deleted = 0", appA)).isZero();
        assertThat(count("SELECT count(*) FROM t_chat_room WHERE id = ? AND deleted = 1", appA)).isEqualTo(1);
        // the app is no longer addressable
        assertThat(json(get("/apps/" + appA + "/conversations", tokenA)).path("code").asText())
                .isEqualTo(AppErrorCode.APP_NOT_FOUND.code());
        assertThat(workspaceProperties.roomPath(userAId, appA)).doesNotExist();
    }

    // ==================================================================
    // helpers
    // ==================================================================

    /**
     * Inserts an APP room directly (no createApp/preview/agent). When
     * {@code insertDefaultConversation} is true the default conversation row exists; otherwise
     * the room simulates a legacy room that only has the synthesized default conversation.
     */
    private String insertAppRoom(String ownerId, String currentConversationId, boolean insertDefaultConversation) {
        String appId = "itconv-" + Long.toString(System.nanoTime(), 36) + "-" + APP_SEQ.incrementAndGet();
        String pointer = currentConversationId != null
                ? currentConversationId
                : (insertDefaultConversation ? appId : null);
        jdbc.update("INSERT INTO t_chat_room (id, owner_id, title, agent_ids, room_type, app_template, "
                        + "current_conversation_id, create_time, update_time, deleted) "
                        + "VALUES (?, ?, ?, '[]', 'APP', 'vite-react-ts', ?, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, 0)",
                appId, ownerId, "会话集成测试", pointer);
        if (insertDefaultConversation) {
            jdbc.update("INSERT INTO t_app_conversation (id, room_id, user_id, seq_no) VALUES (?, ?, ?, 0)",
                    appId, appId, ownerId);
        }
        return appId;
    }

    private void insertMessage(String appId, String conversationId, String senderType, String content, long timeMillis) {
        String messageId = "itconv-msg-" + Long.toString(System.nanoTime(), 36) + "-" + MESSAGE_SEQ.incrementAndGet();
        jdbc.update("INSERT INTO t_chat_message (id, room_id, sender_type, sender_id, content, conversation_id, create_time) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?)",
                messageId, appId, senderType,
                "USER".equals(senderType) ? userAId : "itconv-builder",
                content, conversationId, new Timestamp(timeMillis));
    }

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

    private record HttpResult(int status, String body) {
    }
}
