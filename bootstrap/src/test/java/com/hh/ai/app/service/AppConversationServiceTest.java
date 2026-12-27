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

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.hh.ai.app.controller.vo.AppConversationVO;
import com.hh.ai.app.dao.entity.AppConversationDO;
import com.hh.ai.app.dao.entity.AppRunDO;
import com.hh.ai.app.dao.mapper.AppConversationMapper;
import com.hh.ai.app.dao.mapper.AppRunMapper;
import com.hh.ai.chat.dao.entity.ChatMessageDO;
import com.hh.ai.chat.dao.entity.ChatRoomDO;
import com.hh.ai.chat.dao.mapper.ChatMessageMapper;
import com.hh.ai.chat.dao.mapper.ChatRoomMapper;
import com.hh.ai.framework.exception.ClientException;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Build conversation semantics ({@link AppConversationService}): default conversation synthesis,
 * title derivation/truncation, message counts, sequence/id allocation, default-row backfill,
 * activation validation/idempotency, pointer fallback and current-conversation message filtering.
 */
class AppConversationServiceTest {

    private static final String USER_ID = "user-1";
    private static final String OTHER_USER_ID = "user-2";
    private static final String APP_ID = "app-1";
    private static final long BASE_TIME = 1_700_000_000_000L;
    private static final Pattern SET_PATTERN = Pattern.compile(
            "([a-z0-9_]+)\\s*=\\s*#\\{[A-Za-z0-9_]+\\.paramNameValuePairs\\.(MPGENVAL\\d+)}");

    private AppConversationMapper conversationMapper;
    private ChatMessageMapper chatMessageMapper;
    private ChatRoomMapper chatRoomMapper;
    private AppRunMapper runMapper;
    private AppConversationService service;

    private List<AppConversationDO> conversations;
    private List<ChatMessageDO> messages;
    private List<Map<String, Object>> roomUpdateSets;
    private List<AppConversationDO> capabilityUpdates;

    @BeforeEach
    void setUp() {
        initTableInfo(AppConversationDO.class, ChatMessageDO.class, ChatRoomDO.class, AppRunDO.class);
        conversationMapper = mock(AppConversationMapper.class);
        chatMessageMapper = mock(ChatMessageMapper.class);
        chatRoomMapper = mock(ChatRoomMapper.class);
        runMapper = mock(AppRunMapper.class);
        service = new AppConversationService(conversationMapper, chatMessageMapper, chatRoomMapper, runMapper);
        conversations = new ArrayList<>();
        messages = new ArrayList<>();
        roomUpdateSets = new ArrayList<>();
        capabilityUpdates = new ArrayList<>();

        when(conversationMapper.selectList(any())).thenAnswer(invocation -> conversations.stream()
                .sorted(Comparator.comparingInt(row -> row.getSeqNo() == null ? 0 : row.getSeqNo()))
                .map(AppConversationServiceTest::copyConversation)
                .toList());
        when(conversationMapper.selectById(anyString())).thenAnswer(invocation -> {
            String id = invocation.getArgument(0);
            return conversations.stream()
                    .filter(row -> id.equals(row.getId()))
                    .findFirst()
                    .map(AppConversationServiceTest::copyConversation)
                    .orElse(null);
        });
        when(conversationMapper.insert(any(AppConversationDO.class))).thenAnswer(invocation -> {
            AppConversationDO row = invocation.getArgument(0);
            boolean duplicate = conversations.stream().anyMatch(existing ->
                    Objects.equals(existing.getId(), row.getId())
                            || (Objects.equals(existing.getRoomId(), row.getRoomId())
                            && Objects.equals(existing.getSeqNo(), row.getSeqNo())));
            if (duplicate) {
                throw new DuplicateKeyException("duplicate conversation " + row.getId());
            }
            conversations.add(copyConversation(row));
            return 1;
        });
        when(conversationMapper.deleteById(anyString())).thenAnswer(invocation -> {
            String id = invocation.getArgument(0);
            int before = conversations.size();
            conversations.removeIf(row -> id.equals(row.getId()));
            return before - conversations.size();
        });
        when(conversationMapper.delete(any(Wrapper.class))).thenAnswer(invocation -> {
            Wrapper<?> wrapper = invocation.getArgument(0);
            List<Object> values = wrapperValues(wrapper);
            if (values.isEmpty() || !(values.get(0) instanceof String roomId)) {
                return 0;
            }
            int before = conversations.size();
            conversations.removeIf(row -> roomId.equals(row.getRoomId()));
            return before - conversations.size();
        });
        when(conversationMapper.updateById(any(AppConversationDO.class))).thenAnswer(invocation -> {
            AppConversationDO update = invocation.getArgument(0);
            capabilityUpdates.add(copyConversation(update));
            for (int i = 0; i < conversations.size(); i++) {
                AppConversationDO existing = conversations.get(i);
                if (!Objects.equals(existing.getId(), update.getId())) {
                    continue;
                }
                AppConversationDO merged = copyConversation(existing);
                if (update.getSkillIds() != null) {
                    merged.setSkillIds(update.getSkillIds());
                }
                if (update.getMcpConfigIds() != null) {
                    merged.setMcpConfigIds(update.getMcpConfigIds());
                }
                if (update.getUpdateTime() != null) {
                    merged.setUpdateTime(update.getUpdateTime());
                }
                conversations.set(i, merged);
                return 1;
            }
            return 0;
        });
        when(chatMessageMapper.selectList(any())).thenAnswer(invocation -> messages.stream()
                .sorted(Comparator.comparing(ChatMessageDO::getCreateTime,
                        Comparator.nullsLast(Comparator.naturalOrder())))
                .toList());
        when(chatMessageMapper.delete(any(Wrapper.class))).thenAnswer(invocation -> {
            Wrapper<?> wrapper = invocation.getArgument(0);
            List<Object> values = wrapperValues(wrapper);
            int before = messages.size();
            messages.removeIf(message -> values.contains(message.getRoomId())
                    && values.contains(message.getConversationId()));
            return before - messages.size();
        });
        when(runMapper.selectList(any())).thenReturn(List.of());
        when(chatRoomMapper.update(isNull(), any())).thenAnswer(invocation -> {
            LambdaUpdateWrapper<?> wrapper = invocation.getArgument(1);
            roomUpdateSets.add(extractSetValues(wrapper));
            return 1;
        });
    }

    // ------------------------------------------------------------------
    // currentConversationId
    // ------------------------------------------------------------------

    @Test
    void currentConversationIdFallsBackToTheRoomIdOnlyWhenThePointerIsAbsent() {
        ChatRoomDO room = room();
        assertThat(service.currentConversationId(room)).isEqualTo(APP_ID);

        room.setCurrentConversationId("   ");
        assertThat(service.currentConversationId(room)).isEqualTo(APP_ID);

        room.setCurrentConversationId(" " + APP_ID + "-c2 ");
        assertThat(service.currentConversationId(room)).isEqualTo(APP_ID + "-c2");

        assertThat(service.currentConversationId(null)).isNull();
        assertThat(service.currentConversationId(ChatRoomDO.builder().build())).isNull();
    }

    // ------------------------------------------------------------------
    // listConversations: synthesis / titles / counts / current
    // ------------------------------------------------------------------

    @Test
    void listConversationsSynthesizesTheDefaultConversationForALegacyRoomWithoutRows() {
        ChatRoomDO room = room();
        messages.add(message("m1", null, "AGENT", "需要为你来做点什么！", 1_000L));

        List<AppConversationVO> list = service.listConversations(room);

        assertThat(list).singleElement().satisfies(vo -> {
            assertThat(vo.getId()).isEqualTo(APP_ID);
            assertThat(vo.getSeqNo()).isZero();
            assertThat(vo.getTitle()).isEqualTo("初始会话");
            assertThat(vo.isCurrent()).isTrue();
            assertThat(vo.getMessageCount()).isEqualTo(1);
            assertThat(vo.getCreateTime()).isEqualTo(room.getCreateTime());
            assertThat(vo.getUpdateTime()).isEqualTo(room.getUpdateTime());
        });
        // listing is read-only: no row is materialized and the room is not rewritten
        verify(conversationMapper, never()).insert(any(AppConversationDO.class));
        assertNoRoomRowWrite();
    }

    @Test
    void listConversationsDerivesTitlesAndCountsPerConversationInSequenceOrder() {
        ChatRoomDO room = room();
        room.setCurrentConversationId(APP_ID + "-c1");
        conversations.add(row(APP_ID, 0));
        conversations.add(row(APP_ID + "-c1", 1));
        conversations.add(row(APP_ID + "-c2", 2));
        String longRequirement = "一二三四五六七八九十".repeat(2) + "额外";
        messages.add(message("d1", null, "AGENT", "问候", 1_000L));
        messages.add(message("d2", null, "USER", "  把   界面\n改成深色主题  ", 2_000L));
        messages.add(message("d3", null, "AGENT", "好的", 3_000L));
        messages.add(message("c1m1", APP_ID + "-c1", "USER", longRequirement, 4_000L));
        messages.add(message("c2m1", APP_ID + "-c2", "AGENT", "只有助手消息", 5_000L));
        messages.add(message("orphan", "deleted-conversation", "USER", "孤儿消息", 6_000L));

        List<AppConversationVO> list = service.listConversations(room);

        assertThat(list).extracting(AppConversationVO::getId)
                .containsExactly(APP_ID, APP_ID + "-c1", APP_ID + "-c2");
        assertThat(list).extracting(AppConversationVO::getSeqNo).containsExactly(0, 1, 2);

        AppConversationVO defaultConversation = list.get(0);
        assertThat(defaultConversation.getTitle()).isEqualTo("把 界面 改成深色主题");
        assertThat(defaultConversation.getMessageCount())
                .as("null and appId conversation ids both count for the default conversation")
                .isEqualTo(3);
        assertThat(defaultConversation.isCurrent()).isFalse();

        AppConversationVO c1 = list.get(1);
        assertThat(c1.getTitle()).as("first 20 characters plus an ellipsis")
                .isEqualTo("一二三四五六七八九十".repeat(2) + "…");
        assertThat(c1.getMessageCount()).isEqualTo(1);
        assertThat(c1.isCurrent()).isTrue();

        AppConversationVO c2 = list.get(2);
        assertThat(c2.getTitle()).as("no user message on a non-default conversation")
                .isEqualTo("新会话 2");
        assertThat(c2.getMessageCount()).isEqualTo(1);
        assertThat(c2.isCurrent()).isFalse();
    }

    @Test
    void listConversationsTitleUsesTheFirstNonBlankUserMessage() {
        ChatRoomDO room = room();
        room.setCurrentConversationId(APP_ID + "-c1");
        conversations.add(row(APP_ID, 0));
        conversations.add(row(APP_ID + "-c1", 1));
        messages.add(message("m1", APP_ID + "-c1", "USER", "   \t ", 1_000L));
        messages.add(message("m2", APP_ID + "-c1", "USER", "真正的第一条需求", 2_000L));
        messages.add(message("m3", APP_ID + "-c1", "USER", "第二条需求", 3_000L));

        List<AppConversationVO> list = service.listConversations(room);

        assertThat(list.get(0).getTitle()).as("blank legacy user message -> default title").isEqualTo("初始会话");
        assertThat(list.get(1).getTitle()).isEqualTo("真正的第一条需求");
    }

    @Test
    void listConversationsTitleTruncatesByUnicodeCodePointAndNeverSplitsEmoji() {
        ChatRoomDO room = room();
        room.setCurrentConversationId(APP_ID + "-c1");
        conversations.add(row(APP_ID, 0));
        conversations.add(row(APP_ID + "-c1", 1));
        conversations.add(row(APP_ID + "-c2", 2));
        // 20 code points but 22 UTF-16 chars: an emoji counts as one character, so no ellipsis
        String exactly20CodePoints = "😀".repeat(2) + "一二三四五六七八九十" + "ABCDEFGH";
        assertThat(exactly20CodePoints.codePointCount(0, exactly20CodePoints.length())).isEqualTo(20);
        assertThat(exactly20CodePoints.length()).isEqualTo(22);
        // an emoji sits exactly at the 20-code-point boundary
        String emojiAtBoundary = "b".repeat(19) + "😀" + "tail";
        String expectedBoundary = "b".repeat(19) + "😀" + "…";
        // the 21st code point is an emoji: it is dropped whole, taking only 20 code points
        String emojiAs21st = "a".repeat(19) + "😀" + "🚀";
        String expected21st = "a".repeat(19) + "😀" + "…";
        messages.add(message("d1", null, "USER", exactly20CodePoints, 1_000L));
        messages.add(message("c1m1", APP_ID + "-c1", "USER", emojiAtBoundary, 2_000L));
        messages.add(message("c2m1", APP_ID + "-c2", "USER", emojiAs21st, 3_000L));

        List<AppConversationVO> list = service.listConversations(room);

        assertThat(list.get(0).getTitle())
                .as("exactly 20 code points: kept whole, no ellipsis (UTF-16 length is 22)")
                .isEqualTo(exactly20CodePoints)
                .doesNotEndWith("…");
        assertThat(list.get(1).getTitle())
                .as("emoji at the boundary is kept whole, never cut into a lone surrogate")
                .isEqualTo(expectedBoundary);
        assertThat(list.get(2).getTitle())
                .as("21st code point is an emoji: dropped whole after 20 code points")
                .isEqualTo(expected21st);
        // every produced title consists of valid code points (no unpaired surrogate halves)
        for (AppConversationVO vo : list) {
            String title = vo.getTitle();
            for (int i = 0; i < title.length(); i++) {
                char ch = title.charAt(i);
                if (Character.isHighSurrogate(ch)) {
                    assertThat(i + 1).as("high surrogate at %d must be followed by a low surrogate", i)
                            .isLessThan(title.length());
                    assertThat(Character.isLowSurrogate(title.charAt(i + 1))).isTrue();
                    i++;
                } else {
                    assertThat(Character.isLowSurrogate(ch)).as("unpaired low surrogate at %d", i).isFalse();
                }
            }
        }
    }

    @Test
    void listConversationsFallsBackToDefaultCurrentWhenThePointerReferencesAMissingConversation() {
        ChatRoomDO room = room();
        room.setCurrentConversationId(APP_ID + "-c999");
        conversations.add(row(APP_ID, 0));
        conversations.add(row(APP_ID + "-c1", 1));

        List<AppConversationVO> list = service.listConversations(room);

        assertThat(list).hasSize(2);
        assertThat(list.get(0).isCurrent()).as("stale pointer falls back to the default conversation").isTrue();
        assertThat(list.get(1).isCurrent()).isFalse();
        // no implicit repair write
        assertNoRoomRowWrite();
        verify(conversationMapper, never()).insert(any(AppConversationDO.class));
    }

    @Test
    void listConversationsTreatsTheDefaultConversationAsCurrentWhenThePointerEqualsTheAppId() {
        ChatRoomDO room = room();
        room.setCurrentConversationId(APP_ID);
        conversations.add(row(APP_ID, 0));
        conversations.add(row(APP_ID + "-c1", 1));

        List<AppConversationVO> list = service.listConversations(room);

        assertThat(list.get(0).isCurrent()).isTrue();
        assertThat(list.get(1).isCurrent()).isFalse();
    }

    // ------------------------------------------------------------------
    // createConversation
    // ------------------------------------------------------------------

    @Test
    void createConversationAllocatesNextSequenceSetsCurrentAndReturnsTheFullList() {
        ChatRoomDO room = room();
        room.setCurrentConversationId(APP_ID);
        conversations.add(row(APP_ID, 0));
        Date before = room.getUpdateTime();

        List<AppConversationVO> first = service.createConversation(room);

        assertThat(first).extracting(AppConversationVO::getId).containsExactly(APP_ID, APP_ID + "-c1");
        AppConversationVO created = first.get(1);
        assertThat(created.getSeqNo()).isEqualTo(1);
        assertThat(created.getTitle()).isEqualTo("新会话 1");
        assertThat(created.getMessageCount()).isZero();
        assertThat(created.isCurrent()).isTrue();
        assertThat(first.get(0).isCurrent()).isFalse();
        assertThat(conversations).extracting(AppConversationDO::getSeqNo).containsExactly(0, 1);
        assertThat(room.getCurrentConversationId()).isEqualTo(APP_ID + "-c1");
        assertThat(room.getUpdateTime()).isAfter(before);
        // single-column update: only current_conversation_id + update_time, never a full-row write
        assertSinglePointerUpdate(APP_ID + "-c1");

        // second call continues from max(seq_no) + 1
        List<AppConversationVO> second = service.createConversation(room);

        assertThat(second).extracting(AppConversationVO::getId)
                .containsExactly(APP_ID, APP_ID + "-c1", APP_ID + "-c2");
        assertThat(second.get(2).getSeqNo()).isEqualTo(2);
        assertThat(second.get(2).isCurrent()).isTrue();
        assertThat(second.get(1).isCurrent()).isFalse();
        assertThat(room.getCurrentConversationId()).isEqualTo(APP_ID + "-c2");
        assertThat(roomUpdateSets).hasSize(2);
        assertPointerUpdate(roomUpdateSets.get(1), APP_ID + "-c2");
        verify(chatRoomMapper, never()).updateById(any(ChatRoomDO.class));
    }

    @Test
    void createConversationMaterializesTheDefaultRowFirstWhenMissing() {
        ChatRoomDO room = room();
        Date roomCreate = new Date(BASE_TIME - 5_000L);
        Date roomUpdate = new Date(BASE_TIME - 4_000L);
        room.setCreateTime(roomCreate);
        room.setUpdateTime(roomUpdate);

        List<AppConversationVO> list = service.createConversation(room);

        assertThat(list).extracting(AppConversationVO::getId).containsExactly(APP_ID, APP_ID + "-c1");
        assertThat(conversations).hasSize(2);
        AppConversationDO defaultRow = conversations.stream()
                .filter(row -> APP_ID.equals(row.getId())).findFirst().orElseThrow();
        assertThat(defaultRow.getRoomId()).isEqualTo(APP_ID);
        assertThat(defaultRow.getUserId()).isEqualTo(USER_ID);
        assertThat(defaultRow.getSeqNo()).isZero();
        assertThat(defaultRow.getCreateTime()).isEqualTo(roomCreate);
        assertThat(defaultRow.getUpdateTime()).isEqualTo(roomUpdate);
        assertThat(room.getCurrentConversationId()).isEqualTo(APP_ID + "-c1");
        assertSinglePointerUpdate(APP_ID + "-c1");
    }

    @Test
    void createConversationRetriesAfterADuplicateKeyConflict() {
        ChatRoomDO room = room();
        room.setCurrentConversationId(APP_ID);
        conversations.add(row(APP_ID, 0));
        AtomicInteger attempts = new AtomicInteger();
        when(conversationMapper.insert(any(AppConversationDO.class))).thenAnswer(invocation -> {
            AppConversationDO row = invocation.getArgument(0);
            if (attempts.incrementAndGet() == 1) {
                // another writer created the same sequence first
                conversations.add(copyConversation(row));
                throw new DuplicateKeyException("duplicate conversation " + row.getId());
            }
            conversations.add(copyConversation(row));
            return 1;
        });

        List<AppConversationVO> list = service.createConversation(room);

        assertThat(attempts.get()).isEqualTo(2);
        assertThat(list).extracting(AppConversationVO::getId)
                .containsExactly(APP_ID, APP_ID + "-c1", APP_ID + "-c2");
        assertThat(room.getCurrentConversationId()).isEqualTo(APP_ID + "-c2");
        assertSinglePointerUpdate(APP_ID + "-c2");
    }

    @Test
    void createConversationReportsBusyAfterRepeatedConflictsWithoutUpdatingTheRoom() {
        ChatRoomDO room = room();
        room.setCurrentConversationId(APP_ID);
        conversations.add(row(APP_ID, 0));
        when(conversationMapper.insert(any(AppConversationDO.class)))
                .thenThrow(new DuplicateKeyException("duplicate"));

        assertThatThrownBy(() -> service.createConversation(room))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020002"));

        verify(conversationMapper, times(3)).insert(any(AppConversationDO.class));
        assertThat(room.getCurrentConversationId()).isEqualTo(APP_ID);
        assertThat(roomUpdateSets).isEmpty();
        assertNoRoomRowWrite();
    }

    // ------------------------------------------------------------------
    // activateConversation
    // ------------------------------------------------------------------

    @Test
    void activateConversationSwitchesToAnExistingConversationAndUpdatesTheRoom() {
        ChatRoomDO room = room();
        room.setCurrentConversationId(APP_ID);
        conversations.add(row(APP_ID, 0));
        conversations.add(row(APP_ID + "-c1", 1));
        Date before = room.getUpdateTime();

        List<AppConversationVO> list = service.activateConversation(room, APP_ID + "-c1");

        assertThat(list).extracting(AppConversationVO::getId).containsExactly(APP_ID, APP_ID + "-c1");
        assertThat(list.get(0).isCurrent()).isFalse();
        assertThat(list.get(1).isCurrent()).isTrue();
        assertThat(room.getCurrentConversationId()).isEqualTo(APP_ID + "-c1");
        assertThat(room.getUpdateTime()).isAfter(before);
        assertSinglePointerUpdate(APP_ID + "-c1");
        verify(conversationMapper).selectById(APP_ID + "-c1");
    }

    @Test
    void activateConversationIsIdempotentWhenTargetIsAlreadyCurrent() {
        ChatRoomDO room = room();
        room.setCurrentConversationId(APP_ID + "-c1");
        conversations.add(row(APP_ID, 0));
        conversations.add(row(APP_ID + "-c1", 1));

        List<AppConversationVO> list = service.activateConversation(room, "  " + APP_ID + "-c1  ");

        assertThat(list).extracting(AppConversationVO::getId).containsExactly(APP_ID, APP_ID + "-c1");
        assertThat(list.get(1).isCurrent()).isTrue();
        assertThat(room.getCurrentConversationId()).isEqualTo(APP_ID + "-c1");
        assertThat(roomUpdateSets).isEmpty();
        assertNoRoomRowWrite();
        verify(conversationMapper, never()).selectById(anyString());
        verify(conversationMapper, never()).insert(any(AppConversationDO.class));
    }

    @Test
    void activateConversationAllowsTheVirtualDefaultConversationWithoutMaterializingItsRow() {
        ChatRoomDO room = room();
        room.setCurrentConversationId(APP_ID + "-c1");
        conversations.add(row(APP_ID + "-c1", 1));

        List<AppConversationVO> list = service.activateConversation(room, APP_ID);

        assertThat(list).extracting(AppConversationVO::getId).containsExactly(APP_ID, APP_ID + "-c1");
        assertThat(list.get(0).isCurrent()).isTrue();
        assertThat(list.get(0).getSeqNo()).isZero();
        assertThat(list.get(1).isCurrent()).isFalse();
        assertThat(room.getCurrentConversationId()).isEqualTo(APP_ID);
        assertSinglePointerUpdate(APP_ID);
        verify(conversationMapper, never()).insert(any(AppConversationDO.class));
    }

    @Test
    void activateConversationRejectsBlankUnknownAndForeignConversationsWithA020015() {
        ChatRoomDO room = room();
        room.setCurrentConversationId(APP_ID);
        conversations.add(row(APP_ID, 0));
        conversations.add(row(APP_ID + "-c1", 1));
        conversations.add(AppConversationDO.builder()
                .id("app-2-c1").roomId("app-2").userId(OTHER_USER_ID).seqNo(1)
                .createTime(new Date(BASE_TIME)).updateTime(new Date(BASE_TIME)).build());

        for (String candidate : new String[]{null, "", "   ", "missing", "app-2-c1"}) {
            assertThatThrownBy(() -> service.activateConversation(room, candidate))
                    .as("candidate=%s", candidate)
                    .isInstanceOf(ClientException.class)
                    .satisfies(ex -> {
                        assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020015");
                        assertThat(((ClientException) ex).getErrorMessage()).isEqualTo("会话不存在");
                    });
        }

        assertThat(room.getCurrentConversationId()).isEqualTo(APP_ID);
        assertThat(roomUpdateSets).isEmpty();
        assertNoRoomRowWrite();
    }

    // ------------------------------------------------------------------
    // creation helpers / deletion helpers
    // ------------------------------------------------------------------

    @Test
    void createDefaultConversationIsIdempotentAndKeepsExistingRows() {
        ChatRoomDO room = room();
        Date existingTime = new Date(BASE_TIME);
        conversations.add(row(APP_ID, 0));

        service.createDefaultConversation(room);

        verify(conversationMapper, never()).insert(any(AppConversationDO.class));
        assertThat(conversations).hasSize(1);
        assertThat(conversations.get(0).getCreateTime()).isEqualTo(existingTime);

        // no row yet: the default row is inserted with the room's ids/timestamps
        conversations.clear();
        service.createDefaultConversation(room);
        assertThat(conversations).singleElement().satisfies(row -> {
            assertThat(row.getId()).isEqualTo(APP_ID);
            assertThat(row.getRoomId()).isEqualTo(APP_ID);
            assertThat(row.getUserId()).isEqualTo(USER_ID);
            assertThat(row.getSeqNo()).isZero();
            assertThat(row.getCreateTime()).isEqualTo(room.getCreateTime());
            assertThat(row.getUpdateTime()).isEqualTo(room.getUpdateTime());
        });
    }

    @Test
    void listConversationIdsAlwaysIncludesTheDefaultSessionRowsAndCurrentPointer() {
        ChatRoomDO room = room();
        room.setCurrentConversationId(APP_ID + "-c9");
        conversations.add(row(APP_ID, 0));
        conversations.add(row(APP_ID + "-c1", 1));

        assertThat(service.listConversationIds(room))
                .containsExactly(APP_ID, APP_ID + "-c1", APP_ID + "-c9");

        // no rows and no pointer: the default session is still cleaned up
        conversations.clear();
        room.setCurrentConversationId(null);
        assertThat(service.listConversationIds(room)).containsExactly(APP_ID);

        room.setCurrentConversationId(APP_ID + "-c7");
        assertThat(service.listConversationIds(room)).containsExactly(APP_ID, APP_ID + "-c7");

        assertThat(service.listConversationIds(null)).isEmpty();
    }

    @Test
    void deleteConversationsForRoomDeletesOnlyThatRoomsRows() {
        conversations.add(row(APP_ID, 0));
        conversations.add(row(APP_ID + "-c1", 1));
        conversations.add(AppConversationDO.builder()
                .id("app-2").roomId("app-2").userId(OTHER_USER_ID).seqNo(0)
                .createTime(new Date(BASE_TIME)).updateTime(new Date(BASE_TIME)).build());

        service.deleteConversationsForRoom(APP_ID);

        assertThat(conversations).extracting(AppConversationDO::getId).containsExactly("app-2");

        service.deleteConversationsForRoom("  ");
        verify(conversationMapper, times(1)).delete(any(Wrapper.class));
    }

    // ------------------------------------------------------------------
    // listCurrentMessages
    // ------------------------------------------------------------------

    @Test
    void listCurrentMessagesDefaultConversationMatchesLegacyNullBlankAndDefaultIdsInAscendingOrder() {
        ChatRoomDO room = room();
        messages.add(message("m4", APP_ID + "-c1", "USER", "新会话消息", 4_000L));
        messages.add(message("m2", null, "USER", "旧消息", 2_000L));
        messages.add(message("m1", APP_ID, "AGENT", "问候", 1_000L));
        messages.add(message("m3", "  ", "USER", "空白会话 id 的旧消息", 3_000L));
        messages.add(message("m5", APP_ID + "-c1", "AGENT", "新会话回复", 5_000L));

        List<ChatMessageDO> result = service.listCurrentMessages(room);

        assertThat(result).extracting(ChatMessageDO::getId).containsExactly("m1", "m2", "m3");
    }

    @Test
    void listCurrentMessagesNonDefaultConversationMatchesOnlyItsOwnId() {
        ChatRoomDO room = room();
        messages.add(message("m1", null, "USER", "旧消息", 1_000L));
        messages.add(message("m2", APP_ID, "AGENT", "问候", 2_000L));
        messages.add(message("m3", APP_ID + "-c1", "USER", "新会话消息", 3_000L));
        messages.add(message("m4", APP_ID + "-c1", "AGENT", "新会话回复", 4_000L));

        room.setCurrentConversationId(APP_ID + "-c1");
        assertThat(service.listCurrentMessages(room))
                .extracting(ChatMessageDO::getId).containsExactly("m3", "m4");

        // even a stale pointer never falls back to legacy default rows
        room.setCurrentConversationId(APP_ID + "-c9");
        assertThat(service.listCurrentMessages(room)).isEmpty();
    }

    @Test
    void listCurrentMessagesReturnsEmptyForMissingRoomOrRoomWithoutMessages() {
        assertThat(service.listCurrentMessages(null)).isEmpty();
        ChatRoomDO room = room();
        assertThat(service.listCurrentMessages(room)).isEmpty();
        verify(chatMessageMapper).selectList(any());
    }

    // ------------------------------------------------------------------
    // mounted Skill / MCP capabilities
    // ------------------------------------------------------------------

    @Test
    void listConversationsExposesMountedCapabilityIdsAndDefaultsToEmptyArrays() {
        ChatRoomDO room = room();
        room.setCurrentConversationId(APP_ID + "-c1");
        AppConversationDO c1 = row(APP_ID + "-c1", 1);
        c1.setSkillIds("[\"skill-1\",\"skill-2\"]");
        c1.setMcpConfigIds("[\"mcp-1\"]");
        conversations.add(row(APP_ID, 0));
        conversations.add(c1);

        List<AppConversationVO> list = service.listConversations(room);

        assertThat(list.get(0).getSkillIds()).isEmpty();
        assertThat(list.get(0).getMcpConfigIds()).isEmpty();
        assertThat(list.get(1).getSkillIds()).containsExactly("skill-1", "skill-2");
        assertThat(list.get(1).getMcpConfigIds()).containsExactly("mcp-1");
    }

    @Test
    void listConversationsToleratesMalformedCapabilityJsonAsEmptyMounts() {
        ChatRoomDO room = room();
        AppConversationDO c1 = row(APP_ID + "-c1", 1);
        c1.setSkillIds("{not-json");
        c1.setMcpConfigIds("");
        conversations.add(row(APP_ID, 0));
        conversations.add(c1);

        List<AppConversationVO> list = service.listConversations(room);

        assertThat(list.get(1).getSkillIds()).isEmpty();
        assertThat(list.get(1).getMcpConfigIds()).isEmpty();
    }

    @Test
    void readCapabilitiesReadsTheConversationMountsAndFallsBackToEmpty() {
        ChatRoomDO room = room();
        AppConversationDO c1 = row(APP_ID + "-c1", 1);
        c1.setSkillIds("[\"skill-1\"]");
        c1.setMcpConfigIds("[\"mcp-9\"]");
        conversations.add(row(APP_ID, 0));
        conversations.add(c1);
        conversations.add(AppConversationDO.builder()
                .id("app-2-c1").roomId("app-2").userId(OTHER_USER_ID).seqNo(1)
                .skillIds("[\"foreign-skill\"]")
                .createTime(new Date(BASE_TIME)).updateTime(new Date(BASE_TIME)).build());

        AppConversationService.MountedCapabilities mounted = service.readCapabilities(room, APP_ID + "-c1");
        assertThat(mounted.skillIds()).containsExactly("skill-1");
        assertThat(mounted.mcpConfigIds()).containsExactly("mcp-9");

        // default row without mounts, missing / foreign / blank conversation, missing room: all empty
        assertThat(service.readCapabilities(room, APP_ID).skillIds()).isEmpty();
        assertThat(service.readCapabilities(room, APP_ID).mcpConfigIds()).isEmpty();
        assertThat(service.readCapabilities(room, APP_ID + "-c9").skillIds()).isEmpty();
        assertThat(service.readCapabilities(room, "app-2-c1").skillIds()).isEmpty();
        assertThat(service.readCapabilities(room, "  ").skillIds()).isEmpty();
        assertThat(service.readCapabilities(room, null).skillIds()).isEmpty();
        assertThat(service.readCapabilities(null, APP_ID).skillIds()).isEmpty();
    }

    @Test
    void updateCapabilitiesMaterializesTheDefaultConversationAndWritesOnlyMountColumns() {
        ChatRoomDO room = room();

        service.updateCapabilities(room, APP_ID,
                java.util.Arrays.asList(" skill-1 ", "skill-1", "", null, "skill-2"),
                List.of("mcp-1"));

        assertThat(capabilityUpdates).hasSize(1);
        AppConversationDO update = capabilityUpdates.get(0);
        assertThat(update.getId()).isEqualTo(APP_ID);
        assertThat(update.getSkillIds()).isEqualTo("[\"skill-1\",\"skill-2\"]");
        assertThat(update.getMcpConfigIds()).isEqualTo("[\"mcp-1\"]");
        assertThat(update.getUpdateTime()).isNotNull();
        assertThat(update.getRoomId()).as("only mount columns + update_time are written").isNull();
        assertThat(update.getUserId()).isNull();
        assertThat(update.getSeqNo()).isNull();
        assertThat(conversations).singleElement().satisfies(row -> {
            assertThat(row.getId()).isEqualTo(APP_ID);
            assertThat(row.getSeqNo()).isZero();
            assertThat(row.getSkillIds()).isEqualTo("[\"skill-1\",\"skill-2\"]");
        });
        assertThat(roomUpdateSets).isEmpty();
        assertNoRoomRowWrite();
    }

    @Test
    void updateCapabilitiesReplacesExistingMountsAndClearingStoresEmptyArrays() {
        ChatRoomDO room = room();
        AppConversationDO c1 = row(APP_ID + "-c1", 1);
        c1.setSkillIds("[\"old-skill\"]");
        c1.setMcpConfigIds("[\"old-mcp\"]");
        conversations.add(row(APP_ID, 0));
        conversations.add(c1);

        service.updateCapabilities(room, APP_ID + "-c1", List.of(), null);

        AppConversationDO updated = conversations.get(1);
        assertThat(updated.getSkillIds()).isEqualTo("[]");
        assertThat(updated.getMcpConfigIds()).isEqualTo("[]");
        assertThat(updated.getSeqNo()).as("untouched columns stay intact").isEqualTo(1);
        assertThat(capabilityUpdates).singleElement().satisfies(update -> {
            assertThat(update.getId()).isEqualTo(APP_ID + "-c1");
            assertThat(update.getSkillIds()).isEqualTo("[]");
            assertThat(update.getMcpConfigIds()).isEqualTo("[]");
            assertThat(update.getRoomId()).isNull();
        });
        List<AppConversationVO> list = service.listConversations(room);
        assertThat(list.get(1).getSkillIds()).isEmpty();
        assertThat(list.get(1).getMcpConfigIds()).isEmpty();
        assertNoRoomRowWrite();
    }

    @Test
    void updateCapabilitiesRejectsBlankUnknownAndForeignConversationsWithA020015() {
        ChatRoomDO room = room();
        conversations.add(row(APP_ID, 0));
        conversations.add(AppConversationDO.builder()
                .id("app-2-c1").roomId("app-2").userId(OTHER_USER_ID).seqNo(1)
                .createTime(new Date(BASE_TIME)).updateTime(new Date(BASE_TIME)).build());

        for (String candidate : new String[]{null, "", "   ", "missing", "app-2-c1"}) {
            assertThatThrownBy(() -> service.updateCapabilities(room, candidate, List.of("skill-1"), List.of()))
                    .as("candidate=%s", candidate)
                    .isInstanceOf(ClientException.class)
                    .satisfies(ex -> {
                        assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020015");
                        assertThat(((ClientException) ex).getErrorMessage()).isEqualTo("会话不存在");
                    });
        }

        assertThat(capabilityUpdates).isEmpty();
        verify(conversationMapper, never()).insert(any(AppConversationDO.class));
        assertNoRoomRowWrite();
    }

    // ------------------------------------------------------------------
    // deleteConversation
    // ------------------------------------------------------------------

    @Test
    void deleteConversationRemovesOnlyItsOwnMessagesAndRowWithoutMovingANonCurrentPointer() {
        ChatRoomDO room = room();
        room.setCurrentConversationId(APP_ID);
        conversations.add(row(APP_ID, 0));
        conversations.add(row(APP_ID + "-c1", 1));
        conversations.add(row(APP_ID + "-c2", 2));
        messages.add(message("d1", null, "USER", "默认会话消息", 1_000L));
        messages.add(message("c1m1", APP_ID + "-c1", "USER", "要删除的会话消息", 2_000L));
        messages.add(message("c1m2", APP_ID + "-c1", "AGENT", "要删除的回复", 3_000L));
        messages.add(message("c2m1", APP_ID + "-c2", "USER", "保留的会话消息", 4_000L));

        service.deleteConversation(room, "  " + APP_ID + "-c1  ");

        assertThat(conversations).extracting(AppConversationDO::getId)
                .containsExactly(APP_ID, APP_ID + "-c2");
        assertThat(messages).extracting(ChatMessageDO::getId).containsExactly("d1", "c2m1");
        assertThat(room.getCurrentConversationId()).isEqualTo(APP_ID);
        assertThat(roomUpdateSets).isEmpty();
        assertNoRoomRowWrite();
        verify(conversationMapper).deleteById(APP_ID + "-c1");
        verify(chatMessageMapper).delete(any(Wrapper.class));
    }

    @Test
    void deleteConversationOfTheCurrentConversationFallsBackToTheDefaultWithASinglePointerUpdate() {
        ChatRoomDO room = room();
        room.setCurrentConversationId(APP_ID + "-c1");
        conversations.add(row(APP_ID, 0));
        conversations.add(row(APP_ID + "-c1", 1));
        conversations.add(row(APP_ID + "-c2", 2));
        messages.add(message("c1m1", APP_ID + "-c1", "USER", "当前会话消息", 2_000L));
        Date before = room.getUpdateTime();

        service.deleteConversation(room, APP_ID + "-c1");

        assertThat(room.getCurrentConversationId()).isEqualTo(APP_ID);
        assertThat(room.getUpdateTime()).isAfter(before);
        assertSinglePointerUpdate(APP_ID);
        assertThat(service.listConversations(room)).extracting(AppConversationVO::getId)
                .containsExactly(APP_ID, APP_ID + "-c2");
        assertThat(service.listConversations(room).get(0).isCurrent()).isTrue();
        assertThat(service.listConversations(room).get(1).isCurrent()).isFalse();
    }

    @Test
    void deleteConversationRejectsTheDefaultConversationWithA020020() {
        ChatRoomDO room = room();
        room.setCurrentConversationId(APP_ID);
        conversations.add(row(APP_ID, 0));
        messages.add(message("d1", APP_ID, "USER", "默认会话消息", 1_000L));

        for (String candidate : new String[]{APP_ID, "  " + APP_ID + "  "}) {
            assertThatThrownBy(() -> service.deleteConversation(room, candidate))
                    .isInstanceOf(ClientException.class)
                    .satisfies(ex -> {
                        assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020020");
                        assertThat(((ClientException) ex).getErrorMessage()).isEqualTo("默认会话不可删除");
                    });
        }
        assertThat(conversations).hasSize(1);
        assertThat(messages).hasSize(1);
        verify(conversationMapper, never()).deleteById(anyString());
        verify(chatMessageMapper, never()).delete(any(Wrapper.class));
        assertNoRoomRowWrite();
    }

    @Test
    void deleteConversationRejectsBlankUnknownAndForeignConversationsWithA020015() {
        ChatRoomDO room = room();
        room.setCurrentConversationId(APP_ID);
        conversations.add(row(APP_ID, 0));
        conversations.add(AppConversationDO.builder()
                .id("app-2-c1").roomId("app-2").userId(OTHER_USER_ID).seqNo(1)
                .createTime(new Date(BASE_TIME)).updateTime(new Date(BASE_TIME)).build());

        for (String candidate : new String[]{null, "", "   ", "missing", "app-2-c1"}) {
            assertThatThrownBy(() -> service.deleteConversation(room, candidate))
                    .as("candidate=%s", candidate)
                    .isInstanceOf(ClientException.class)
                    .satisfies(ex -> {
                        assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020015");
                        assertThat(((ClientException) ex).getErrorMessage()).isEqualTo("会话不存在");
                    });
        }
        assertThat(conversations).extracting(AppConversationDO::getId).containsExactly(APP_ID, "app-2-c1");
        verify(conversationMapper, never()).deleteById(anyString());
        verify(chatMessageMapper, never()).delete(any(Wrapper.class));
        assertNoRoomRowWrite();
    }

    @Test
    void createConversationKeepsSequenceMonotonicAfterDeletingAConversationReferencedByRuns() {
        ChatRoomDO room = room();
        room.setCurrentConversationId(APP_ID + "-c2");
        conversations.add(row(APP_ID, 0));
        conversations.add(row(APP_ID + "-c1", 1));
        conversations.add(row(APP_ID + "-c2", 2));
        when(runMapper.selectList(any())).thenReturn(List.of(AppRunDO.builder()
                .id("run-old").roomId(APP_ID).conversationId(APP_ID + "-c2").build()));

        service.deleteConversation(room, APP_ID + "-c2");
        List<AppConversationVO> afterCreate = service.createConversation(room);

        assertThat(afterCreate).extracting(AppConversationVO::getId)
                .containsExactly(APP_ID, APP_ID + "-c1", APP_ID + "-c3");
        assertThat(afterCreate.get(2).getSeqNo()).isEqualTo(3);
        assertThat(afterCreate.get(2).isCurrent()).isTrue();
        assertThat(room.getCurrentConversationId()).isEqualTo(APP_ID + "-c3");
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private ChatRoomDO room() {
        return ChatRoomDO.builder()
                .id(APP_ID)
                .ownerId(USER_ID)
                .title("待办应用")
                .agentIds("[]")
                .roomType("APP")
                .appTemplate("vite-react-ts")
                .activeVersionId("v0")
                .createTime(new Date(BASE_TIME - 2_000L))
                .updateTime(new Date(BASE_TIME - 1_000L))
                .deleted(0)
                .build();
    }

    private static AppConversationDO row(String id, int seqNo) {
        return AppConversationDO.builder()
                .id(id)
                .roomId(APP_ID)
                .userId(USER_ID)
                .seqNo(seqNo)
                .createTime(new Date(BASE_TIME + seqNo * 1_000L))
                .updateTime(new Date(BASE_TIME + seqNo * 1_000L))
                .build();
    }

    private static ChatMessageDO message(String id, String conversationId, String senderType,
                                         String content, long timeMillis) {
        return ChatMessageDO.builder()
                .id(id)
                .roomId(APP_ID)
                .conversationId(conversationId)
                .senderType(senderType)
                .senderId("USER".equals(senderType) ? USER_ID : "builder-1")
                .content(content)
                .createTime(new Date(timeMillis))
                .build();
    }

    private static AppConversationDO copyConversation(AppConversationDO source) {
        if (source == null) {
            return null;
        }
        return AppConversationDO.builder()
                .id(source.getId())
                .roomId(source.getRoomId())
                .userId(source.getUserId())
                .seqNo(source.getSeqNo())
                .skillIds(source.getSkillIds())
                .mcpConfigIds(source.getMcpConfigIds())
                .createTime(source.getCreateTime())
                .updateTime(source.getUpdateTime())
                .build();
    }

    private void assertNoRoomRowWrite() {
        verify(chatRoomMapper, never()).updateById(any(ChatRoomDO.class));
        verify(chatRoomMapper, never()).update(isNull(), any());
    }

    private void assertSinglePointerUpdate(String expectedConversationId) {
        assertThat(roomUpdateSets).hasSize(1);
        assertPointerUpdate(roomUpdateSets.get(0), expectedConversationId);
        verify(chatRoomMapper, never()).updateById(any(ChatRoomDO.class));
    }

    private static void assertPointerUpdate(Map<String, Object> sets, String expectedConversationId) {
        assertThat(sets).as("single-column update touches only current_conversation_id and update_time")
                .containsOnlyKeys("current_conversation_id", "update_time");
        assertThat(sets.get("current_conversation_id")).isEqualTo(expectedConversationId);
        assertThat(sets.get("update_time")).isInstanceOf(Date.class);
    }

    private static Map<String, Object> extractSetValues(LambdaUpdateWrapper<?> wrapper) {
        String sqlSet = wrapper.getSqlSet();
        Map<String, Object> params = wrapper.getParamNameValuePairs();
        Map<String, Object> values = new LinkedHashMap<>();
        if (sqlSet == null || sqlSet.isBlank()) {
            return values;
        }
        Matcher matcher = SET_PATTERN.matcher(sqlSet);
        while (matcher.find()) {
            values.put(matcher.group(1), params.get(matcher.group(2)));
        }
        return values;
    }

    private static void initTableInfo(Class<?>... entities) {
        MybatisConfiguration configuration = new MybatisConfiguration();
        for (Class<?> entity : entities) {
            if (TableInfoHelper.getTableInfo(entity) == null) {
                TableInfoHelper.initTableInfo(new MapperBuilderAssistant(configuration, ""), entity);
            }
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static List<Object> wrapperValues(Wrapper wrapper) {
        wrapper.getSqlSegment();
        if (wrapper instanceof AbstractWrapper<?, ?, ?> abstractWrapper) {
            return new ArrayList<>(abstractWrapper.getParamNameValuePairs().values());
        }
        return List.of();
    }
}
