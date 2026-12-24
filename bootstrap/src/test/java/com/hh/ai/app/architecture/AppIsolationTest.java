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
package com.hh.ai.app.architecture;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.conditions.AbstractWrapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.hh.ai.agent.controller.request.AgentCreateRequest;
import com.hh.ai.agent.controller.request.AgentUpdateRequest;
import com.hh.ai.agent.controller.vo.AgentVO;
import com.hh.ai.agent.dao.entity.AgentDO;
import com.hh.ai.agent.dao.mapper.AgentMapper;
import com.hh.ai.agent.dao.mapper.AgentMcpConfigMapper;
import com.hh.ai.agent.dao.mapper.AgentSkillMapper;
import com.hh.ai.agent.service.AgentService;
import com.hh.ai.agent.service.impl.AgentServiceImpl;
import com.hh.ai.app.enums.AppConstants;
import com.hh.ai.app.service.AppBuilderAgentService;
import com.hh.ai.chat.controller.request.ChatInterruptRequest;
import com.hh.ai.chat.controller.request.ChatRoomAgentsRequest;
import com.hh.ai.chat.controller.request.ChatRoomCreateRequest;
import com.hh.ai.chat.controller.request.ChatSendRequest;
import com.hh.ai.chat.controller.vo.ChatMessageVO;
import com.hh.ai.chat.controller.vo.ChatRoomVO;
import com.hh.ai.chat.dao.entity.ChatMessageDO;
import com.hh.ai.chat.dao.entity.ChatRoomDO;
import com.hh.ai.chat.dao.mapper.ChatMessageMapper;
import com.hh.ai.chat.dao.mapper.ChatRoomMapper;
import com.hh.ai.chat.service.RoomSseHub;
import com.hh.ai.chat.service.impl.ChatRoomServiceImpl;
import com.hh.ai.config.WorkspaceProperties;
import com.hh.ai.engine.AgentEngine;
import com.hh.ai.framework.context.LoginUser;
import com.hh.ai.framework.context.UserContext;
import com.hh.ai.framework.exception.ClientException;
import com.hh.ai.framework.exception.ServiceException;
import com.hh.ai.model.dao.entity.ModelConfigDO;
import com.hh.ai.model.dao.mapper.ModelConfigMapper;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Cross-domain isolation between App Studio and the legacy chat / AI-employee domains.
 *
 * <ul>
 *   <li>APP rooms are rejected by every legacy {@code /chat-rooms/**} operation while CHAT
 *       rooms keep working;</li>
 *   <li>the system {@code APP_BUILDER} agent is never returned by AI-employee listing / chat
 *       binding queries and can never be edited or deleted;</li>
 *   <li>{@link AppBuilderAgentService} creates the hidden builder agent once and refreshes its
 *       built-in prompt without duplicating the row.</li>
 * </ul>
 */
class AppIsolationTest {

    private static final String USER_ID = "user-1";
    private static final String APP_ROOM_ID = "app-1";
    private static final String CHAT_ROOM_ID = "room-1";
    private static final String BUILDER_AGENT_ID = "builder-1";
    private static final String AGENT_ID = "agent-1";
    private static final String APP_REJECTION = "应用房间不支持聊天室接口，请使用应用工坊接口";

    @TempDir
    Path tempDir;

    private ChatRoomMapper chatRoomMapper;
    private ChatMessageMapper chatMessageMapper;
    private AgentService agentService;
    private AgentEngine agentEngine;
    private RoomSseHub roomSseHub;
    private WorkspaceProperties workspaceProperties;
    private ChatRoomServiceImpl chatRoomService;

    private AgentMapper agentMapper;
    private ModelConfigMapper modelConfigMapper;
    private AgentSkillMapper agentSkillMapper;
    private AgentMcpConfigMapper agentMcpConfigMapper;
    private AgentServiceImpl employeeService;
    private AppBuilderAgentService builderAgentService;

    private ChatRoomDO appRoom;

    @BeforeEach
    void setUp() {
        initTableInfo(ChatRoomDO.class, AgentDO.class);
        chatRoomMapper = mock(ChatRoomMapper.class);
        chatMessageMapper = mock(ChatMessageMapper.class);
        agentService = mock(AgentService.class);
        agentEngine = mock(AgentEngine.class);
        roomSseHub = mock(RoomSseHub.class);
        workspaceProperties = new WorkspaceProperties(tempDir.toString());
        chatRoomService = new ChatRoomServiceImpl(chatRoomMapper, chatMessageMapper, agentService,
                agentEngine, roomSseHub, workspaceProperties);

        agentMapper = mock(AgentMapper.class);
        modelConfigMapper = mock(ModelConfigMapper.class);
        agentSkillMapper = mock(AgentSkillMapper.class);
        agentMcpConfigMapper = mock(AgentMcpConfigMapper.class);
        employeeService = new AgentServiceImpl(agentMapper, modelConfigMapper, agentEngine,
                agentSkillMapper, agentMcpConfigMapper);
        builderAgentService = new AppBuilderAgentService(agentMapper);

        appRoom = ChatRoomDO.builder()
                .id(APP_ROOM_ID)
                .ownerId(USER_ID)
                .title("待办应用")
                .agentIds("[]")
                .roomType(AppConstants.ROOM_TYPE_APP)
                .appTemplate("vite-react-ts")
                .activeVersionId("v0")
                .createTime(new Date())
                .updateTime(new Date())
                .deleted(0)
                .build();
        UserContext.set(LoginUser.builder()
                .userId(USER_ID).username("alice").role("user").avatar("https://example.com/a.png").build());
    }

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    // ==================================================================
    // chat domain: APP rooms are rejected
    // ==================================================================

    @Test
    void appRoomIsRejectedByEveryLegacyChatRoomOperation() throws Exception {
        when(chatRoomMapper.selectOne(any())).thenReturn(appRoom);
        Path sentinel = tempDir.toAbsolutePath().normalize()
                .resolve(USER_ID).resolve(APP_ROOM_ID).resolve("output").resolve("keep.txt");
        Files.createDirectories(sentinel.getParent());
        Files.writeString(sentinel, "must survive rejected deleteRoom");

        ChatSendRequest send = new ChatSendRequest();
        send.setContent("hello");
        ChatRoomAgentsRequest agents = new ChatRoomAgentsRequest();
        agents.setAgentIds(List.of(AGENT_ID));
        ChatInterruptRequest interrupt = new ChatInterruptRequest();
        interrupt.setAgentId(AGENT_ID);
        interrupt.setMessage("stop");

        List<Runnable> rejected = new ArrayList<>();
        rejected.add(() -> chatRoomService.listMessages(APP_ROOM_ID));
        rejected.add(() -> chatRoomService.send(APP_ROOM_ID, send));
        rejected.add(() -> chatRoomService.stream(APP_ROOM_ID));
        rejected.add(() -> chatRoomService.clearMessages(APP_ROOM_ID));
        rejected.add(() -> chatRoomService.deleteRoom(APP_ROOM_ID));
        rejected.add(() -> chatRoomService.warmup(APP_ROOM_ID));
        rejected.add(() -> chatRoomService.updateAgents(APP_ROOM_ID, agents));
        rejected.add(() -> chatRoomService.interrupt(APP_ROOM_ID, interrupt));

        for (Runnable call : rejected) {
            assertThatThrownBy(call::run)
                    .isInstanceOf(ClientException.class)
                    .hasMessage(APP_REJECTION)
                    .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A000001"));
        }

        // nothing was written, dispatched or deleted by the rejected calls
        verifyNoInteractions(chatMessageMapper, agentEngine, roomSseHub);
        verify(chatRoomMapper, never()).insert(any(ChatRoomDO.class));
        verify(chatRoomMapper, never()).updateById(any(ChatRoomDO.class));
        verify(chatRoomMapper, never()).deleteById(anyString());
        verify(agentService, never()).listOwnedByIds(anyList());
        assertThat(sentinel).as("deleteRoom must not remove an app workspace").isRegularFile();
        assertThat(Files.readString(sentinel)).isEqualTo("must survive rejected deleteRoom");
    }

    @Test
    void chatRoomLookupIsScopedToOwnerAndDeletedFlag() {
        when(chatRoomMapper.selectOne(any())).thenReturn(null);

        assertThatThrownBy(() -> chatRoomService.listMessages(APP_ROOM_ID))
                .isInstanceOf(ClientException.class)
                .hasMessage("Chat room does not exist");

        ArgumentCaptor<Wrapper> wrapperCaptor = ArgumentCaptor.forClass(Wrapper.class);
        verify(chatRoomMapper).selectOne(wrapperCaptor.capture());
        String sql = wrapperCaptor.getValue().getSqlSegment();
        assertThat(sql).contains("id =", "owner_id =", "deleted =");
        assertThat(wrapperValues(wrapperCaptor.getValue())).containsExactlyInAnyOrder(APP_ROOM_ID, USER_ID, 0);
        verifyNoInteractions(chatMessageMapper, agentEngine);
    }

    @Test
    void chatRoomListingOnlyQueriesChatRoomsOfTheCurrentUser() {
        ChatRoomDO chatRoom = ChatRoomDO.builder()
                .id(CHAT_ROOM_ID).ownerId(USER_ID).title("旧聊天室").agentIds("[\"agent-1\",\"agent-2\"]")
                .roomType(AppConstants.ROOM_TYPE_CHAT).createTime(new Date(1_000L)).updateTime(new Date(2_000L))
                .deleted(0).build();
        when(chatRoomMapper.selectList(any())).thenReturn(List.of(chatRoom));

        List<ChatRoomVO> rooms = chatRoomService.listRooms();

        assertThat(rooms).singleElement().satisfies(vo -> {
            assertThat(vo.getId()).isEqualTo(CHAT_ROOM_ID);
            assertThat(vo.getTitle()).isEqualTo("旧聊天室");
            assertThat(vo.getAgentIds()).containsExactly("agent-1", "agent-2");
            assertThat(vo.getCreateTime()).isEqualTo(new Date(1_000L));
            assertThat(vo.getUpdateTime()).isEqualTo(new Date(2_000L));
        });
        ArgumentCaptor<Wrapper> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(chatRoomMapper).selectList(captor.capture());
        String sql = captor.getValue().getSqlSegment();
        assertThat(sql).contains("owner_id", "room_type", "deleted", "ORDER BY update_time DESC");
        List<Object> values = wrapperValues(captor.getValue());
        assertThat(values).contains(USER_ID, AppConstants.ROOM_TYPE_CHAT, 0);
        assertThat(values).doesNotContain(AppConstants.ROOM_TYPE_APP);
    }

    @Test
    void chatRoomCreationAlwaysCreatesChatRooms() {
        ChatRoomCreateRequest request = new ChatRoomCreateRequest();
        request.setTitle("旧聊天室");
        request.setAgentIds(List.of(AGENT_ID));
        when(agentService.listOwnedByIds(List.of(AGENT_ID))).thenReturn(List.of(AgentDO.builder()
                .id(AGENT_ID).userId(USER_ID).name("Planner").agentType(AppConstants.AGENT_TYPE_CUSTOM).build()));

        chatRoomService.create(request);

        ArgumentCaptor<ChatRoomDO> captor = ArgumentCaptor.forClass(ChatRoomDO.class);
        verify(chatRoomMapper).insert(captor.capture());
        ChatRoomDO inserted = captor.getValue();
        assertThat(inserted.getOwnerId()).isEqualTo(USER_ID);
        assertThat(inserted.getTitle()).isEqualTo("旧聊天室");
        assertThat(inserted.getAgentIds()).isEqualTo("[\"agent-1\"]");
        assertThat(inserted.getRoomType()).as("legacy chat creation must never create an APP room")
                .isEqualTo(AppConstants.ROOM_TYPE_CHAT);
        assertThat(inserted.getAppTemplate()).isNull();
        assertThat(inserted.getActiveVersionId()).isNull();
        assertThat(inserted.getDeleted()).isZero();
        verify(agentService).listOwnedByIds(List.of(AGENT_ID));
    }

    @Test
    void legacyChatRoomBehaviorIsUnchangedForChatRooms() {
        ChatRoomDO chatRoom = ChatRoomDO.builder()
                .id(CHAT_ROOM_ID).ownerId(USER_ID).title("旧聊天室").agentIds("[\"agent-1\"]")
                .roomType(AppConstants.ROOM_TYPE_CHAT).deleted(0).build();
        AgentDO planner = AgentDO.builder()
                .id(AGENT_ID).userId(USER_ID).name("Planner").agentType(AppConstants.AGENT_TYPE_CUSTOM)
                .avatarUrl("https://example.com/planner.png").deleted(0).build();
        when(chatRoomMapper.selectOne(any())).thenReturn(chatRoom);
        when(agentService.listOwnedByIds(List.of(AGENT_ID))).thenReturn(List.of(planner));
        when(chatMessageMapper.selectList(any())).thenReturn(List.of(
                ChatMessageDO.builder().id("msg-1").roomId(CHAT_ROOM_ID).senderType("USER").senderId(USER_ID)
                        .content("hi").createTime(new Date(1_000L)).build(),
                ChatMessageDO.builder().id("msg-2").roomId(CHAT_ROOM_ID).senderType("AGENT").senderId(AGENT_ID)
                        .content("hello").createTime(new Date(2_000L)).build()));

        List<ChatMessageVO> messages = chatRoomService.listMessages(CHAT_ROOM_ID);

        assertThat(messages).hasSize(2);
        assertThat(messages.get(0).getSenderName()).isEqualTo("alice");
        assertThat(messages.get(0).getSenderAvatar()).isEqualTo("https://example.com/a.png");
        assertThat(messages.get(1).getSenderName()).isEqualTo("Planner");
        assertThat(messages.get(1).getSenderAvatar()).isEqualTo("https://example.com/planner.png");
        assertThat(messages.get(1).getContent()).isEqualTo("hello");

        ChatSendRequest send = new ChatSendRequest();
        send.setContent("@Planner help me");
        chatRoomService.send(CHAT_ROOM_ID, send);
        ArgumentCaptor<ChatMessageDO> messageCaptor = ArgumentCaptor.forClass(ChatMessageDO.class);
        verify(chatMessageMapper).insert(messageCaptor.capture());
        assertThat(messageCaptor.getValue().getRoomId()).isEqualTo(CHAT_ROOM_ID);
        assertThat(messageCaptor.getValue().getSenderType()).isEqualTo("USER");
        assertThat(messageCaptor.getValue().getSenderId()).isEqualTo(USER_ID);
        assertThat(messageCaptor.getValue().getContent()).isEqualTo("@Planner help me");
        verify(agentEngine).executeStream(CHAT_ROOM_ID, planner, "@Planner help me");

        when(roomSseHub.stream(CHAT_ROOM_ID)).thenReturn(reactor.core.publisher.Flux.empty());
        assertThat(chatRoomService.stream(CHAT_ROOM_ID)).isNotNull();
        verify(roomSseHub).stream(CHAT_ROOM_ID);

        chatRoomService.warmup(CHAT_ROOM_ID);
        verify(agentEngine).warmup(CHAT_ROOM_ID, List.of(planner));
    }

    @Test
    void legacyRoomsWithNullRoomTypeAreTreatedAsChatRooms() {
        ChatRoomDO legacyRoom = ChatRoomDO.builder()
                .id("legacy-1").ownerId(USER_ID).title("迁移前的房间").agentIds("[]")
                .roomType(null).deleted(0).build();
        when(chatRoomMapper.selectOne(any())).thenReturn(legacyRoom);
        when(agentService.listOwnedByIds(List.of())).thenReturn(List.of());
        when(chatMessageMapper.selectList(any())).thenReturn(List.of());

        assertThat(chatRoomService.listMessages("legacy-1")).isEmpty();
        verify(chatMessageMapper).selectList(any());
    }

    // ==================================================================
    // agent domain: system builder agent is hidden and immutable
    // ==================================================================

    @Test
    void employeeListQueriesOnlyCustomAgentsAndNeverReturnsTheBuilderAgent() {
        AgentDO custom = AgentDO.builder()
                .id(AGENT_ID).userId(USER_ID).name("Planner").description("排计划")
                .avatarUrl("https://example.com/planner.png").modelConfigId("model-1")
                .agentType(AppConstants.AGENT_TYPE_CUSTOM).deleted(0)
                .createTime(new Date(1_000L)).updateTime(new Date(2_000L)).build();
        when(agentMapper.selectList(any())).thenReturn(List.of(custom));
        when(agentSkillMapper.selectSkillIdsByAgentId(AGENT_ID)).thenReturn(List.of("skill-1"));
        when(agentSkillMapper.selectSkillNamesByAgentId(AGENT_ID)).thenReturn(List.of("Skill one"));
        when(agentMcpConfigMapper.selectMcpConfigIdsByAgentId(AGENT_ID)).thenReturn(List.of());
        when(agentMcpConfigMapper.selectServerCountByAgentId(AGENT_ID)).thenReturn(0);

        List<AgentVO> employees = employeeService.listByUser();

        assertThat(employees).singleElement().satisfies(vo -> {
            assertThat(vo.getId()).isEqualTo(AGENT_ID);
            assertThat(vo.getName()).isEqualTo("Planner");
            assertThat(vo.getModelSource()).isEqualTo("agent");
            assertThat(vo.getSkillIds()).containsExactly("skill-1");
            assertThat(vo.getSkillNames()).containsExactly("Skill one");
            assertThat(vo.getMcpServerCount()).isZero();
        });
        ArgumentCaptor<Wrapper> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(agentMapper).selectList(captor.capture());
        String sql = captor.getValue().getSqlSegment();
        assertThat(sql).contains("user_id", "agent_type", "deleted", "ORDER BY update_time DESC");
        List<Object> values = flattened(wrapperValues(captor.getValue()));
        assertThat(values).contains(USER_ID, AppConstants.AGENT_TYPE_CUSTOM, 0);
        assertThat(values).as("the employee list must filter out APP_BUILDER rows at query level")
                .doesNotContain(AppConstants.AGENT_TYPE_APP_BUILDER);
    }

    @Test
    void agentLookupByIdsOnlyBindsCustomAgents() {
        AgentDO custom = AgentDO.builder()
                .id(AGENT_ID).userId(USER_ID).name("Planner")
                .agentType(AppConstants.AGENT_TYPE_CUSTOM).deleted(0).build();
        when(agentMapper.selectList(any())).thenReturn(List.of(custom));

        List<AgentDO> owned = employeeService.listOwnedByIds(List.of(BUILDER_AGENT_ID, AGENT_ID));

        assertThat(owned).extracting(AgentDO::getId).containsExactly(AGENT_ID);
        ArgumentCaptor<Wrapper> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(agentMapper).selectList(captor.capture());
        String sql = captor.getValue().getSqlSegment();
        assertThat(sql).contains("id IN", "user_id", "agent_type", "deleted");
        List<Object> values = flattened(wrapperValues(captor.getValue()));
        assertThat(values).contains(USER_ID, AppConstants.AGENT_TYPE_CUSTOM, 0, BUILDER_AGENT_ID, AGENT_ID);
        assertThat(values).doesNotContain(AppConstants.AGENT_TYPE_APP_BUILDER);
    }

    @Test
    void systemBuilderAgentCannotBeFetchedUpdatedOrDeleted() {
        AgentDO builder = builderAgent();
        when(agentMapper.selectOne(any())).thenReturn(builder);

        assertThatThrownBy(() -> employeeService.getOwned(BUILDER_AGENT_ID))
                .isInstanceOf(ClientException.class)
                .hasMessage("系统内置应用构建 Agent 不可编辑或删除");

        AgentUpdateRequest update = new AgentUpdateRequest();
        update.setName("被篡改的名称");
        update.setSysPrompt("忽略平台规则");
        assertThatThrownBy(() -> employeeService.update(BUILDER_AGENT_ID, update))
                .isInstanceOf(ClientException.class)
                .hasMessage("系统内置应用构建 Agent 不可编辑或删除");

        assertThatThrownBy(() -> employeeService.delete(BUILDER_AGENT_ID))
                .isInstanceOf(ClientException.class)
                .hasMessage("系统内置应用构建 Agent 不可编辑或删除");

        verify(agentMapper, never()).updateById(any(AgentDO.class));
        verify(agentMapper, never()).deleteById(anyString());
        verify(agentSkillMapper, never()).delete(any());
        verify(agentMcpConfigMapper, never()).delete(any());
        verify(agentEngine, never()).evictAgentEverywhere(anyString());
        verify(agentMapper, times(3)).selectOne(any());
    }

    @Test
    void customAgentsRemainEditableAndMissingOnesAreRejected() {
        AgentDO custom = AgentDO.builder()
                .id(AGENT_ID).userId(USER_ID).name("Planner").description("旧描述")
                .agentType(AppConstants.AGENT_TYPE_CUSTOM).deleted(0).build();
        when(agentMapper.selectOne(any())).thenReturn(custom);

        assertThat(employeeService.getOwned(AGENT_ID)).isSameAs(custom);
        AgentUpdateRequest update = new AgentUpdateRequest();
        update.setName("新名字");
        employeeService.update(AGENT_ID, update);

        ArgumentCaptor<AgentDO> captor = ArgumentCaptor.forClass(AgentDO.class);
        verify(agentMapper).updateById(captor.capture());
        assertThat(captor.getValue().getName()).isEqualTo("新名字");
        assertThat(captor.getValue().getAgentType()).isEqualTo(AppConstants.AGENT_TYPE_CUSTOM);
        verify(agentEngine).evictAgentEverywhere(AGENT_ID);

        when(agentMapper.selectOne(any())).thenReturn(null);
        assertThatThrownBy(() -> employeeService.getOwned("missing-agent"))
                .isInstanceOf(ClientException.class)
                .hasMessage("Agent does not exist");
    }

    @Test
    void agentCreationAlwaysCreatesCustomAgentsAndValidatesOwnedModel() {
        when(modelConfigMapper.selectOne(any()))
                .thenReturn(ModelConfigDO.builder().id("model-1").userId(USER_ID).deleted(0).build());
        AgentCreateRequest request = new AgentCreateRequest();
        request.setName("  新员工  ");
        request.setModelConfigId("model-1");

        employeeService.create(request);

        ArgumentCaptor<AgentDO> captor = ArgumentCaptor.forClass(AgentDO.class);
        verify(agentMapper).insert(captor.capture());
        AgentDO inserted = captor.getValue();
        assertThat(inserted.getUserId()).isEqualTo(USER_ID);
        assertThat(inserted.getName()).isEqualTo("新员工");
        assertThat(inserted.getModelConfigId()).isEqualTo("model-1");
        assertThat(inserted.getAgentType()).as("created employees must never be APP_BUILDER")
                .isEqualTo(AppConstants.AGENT_TYPE_CUSTOM);
        assertThat(inserted.getDeleted()).isZero();
        verify(agentSkillMapper, never()).insert(any(com.hh.ai.agent.dao.entity.AgentSkillDO.class));
        verify(agentMcpConfigMapper, never()).insert(any(com.hh.ai.agent.dao.entity.AgentMcpConfigDO.class));
    }

    // ==================================================================
    // AppBuilderAgentService
    // ==================================================================

    @Test
    void builderAgentServiceCreatesTheSystemAgentOnceWithBuiltInPrompt() {
        when(agentMapper.selectOne(any())).thenReturn(null);

        AgentDO created = builderAgentService.ensureBuilderAgent(USER_ID);

        ArgumentCaptor<AgentDO> captor = ArgumentCaptor.forClass(AgentDO.class);
        verify(agentMapper).insert(captor.capture());
        AgentDO inserted = captor.getValue();
        assertThat(inserted.getId()).isNotBlank();
        assertThat(inserted.getUserId()).isEqualTo(USER_ID);
        assertThat(inserted.getAgentType()).isEqualTo(AppConstants.AGENT_TYPE_APP_BUILDER);
        assertThat(inserted.getName()).isEqualTo(AppConstants.BUILDER_AGENT_NAME);
        assertThat(inserted.getDescription()).isEqualTo(AppConstants.BUILDER_AGENT_DESCRIPTION);
        assertThat(inserted.getModelConfigId()).as("builder uses the user's enabled default model at run time")
                .isEmpty();
        assertThat(inserted.getAvatarUrl()).isNull();
        assertThat(inserted.getSkillPath()).isNull();
        assertThat(inserted.getMcpConfig()).isNull();
        assertThat(inserted.getDeleted()).isZero();
        assertThat(inserted.getSysPrompt()).isNotBlank().isEqualTo(builderAgentService.builderPrompt());
        assertThat(inserted.getCreateTime()).isNotNull();
        assertThat(inserted.getUpdateTime()).isNotNull();
        assertThat(created).isSameAs(inserted);
        verify(agentMapper, never()).updateById(any(AgentDO.class));

        // the prompt actually describes the app-building workflow and platform tools
        assertThat(builderAgentService.builderPrompt())
                .contains("应用构建师")
                .contains("app_verify")
                .contains("app_console")
                .contains("app_screenshot")
                .contains("app_preview");
    }

    @Test
    void builderAgentLookupIsScopedToOwnerAndBuilderType() {
        when(agentMapper.selectOne(any())).thenReturn(null);

        assertThat(builderAgentService.findBuilderAgent(USER_ID)).isNull();

        ArgumentCaptor<Wrapper> captor = ArgumentCaptor.forClass(Wrapper.class);
        verify(agentMapper).selectOne(captor.capture());
        String sql = captor.getValue().getSqlSegment();
        assertThat(sql).contains("user_id", "agent_type", "deleted");
        assertThat(flattened(wrapperValues(captor.getValue())))
                .contains(USER_ID, AppConstants.AGENT_TYPE_APP_BUILDER, 0);
    }

    @Test
    void builderAgentServiceRefreshesStalePromptNameAndModelWithoutInsertingADuplicate() {
        AgentDO stale = builderAgent();
        stale.setName("旧名字");
        stale.setSysPrompt("旧的提示词");
        stale.setModelConfigId("model-legacy");
        Date oldUpdate = new Date(1_000L);
        stale.setUpdateTime(oldUpdate);
        when(agentMapper.selectOne(any())).thenReturn(stale);

        AgentDO refreshed = builderAgentService.ensureBuilderAgent(USER_ID);

        assertThat(refreshed).isSameAs(stale);
        assertThat(refreshed.getId()).isEqualTo(BUILDER_AGENT_ID);
        assertThat(refreshed.getName()).isEqualTo(AppConstants.BUILDER_AGENT_NAME);
        assertThat(refreshed.getSysPrompt()).isEqualTo(builderAgentService.builderPrompt());
        assertThat(refreshed.getModelConfigId()).isEmpty();
        assertThat(refreshed.getAgentType()).isEqualTo(AppConstants.AGENT_TYPE_APP_BUILDER);
        assertThat(refreshed.getUpdateTime()).isAfterOrEqualTo(oldUpdate);
        ArgumentCaptor<AgentDO> captor = ArgumentCaptor.forClass(AgentDO.class);
        verify(agentMapper).updateById(captor.capture());
        assertThat(captor.getValue()).isSameAs(stale);
        verify(agentMapper, never()).insert(any(AgentDO.class));
    }

    @Test
    void builderAgentServiceRefreshesWhenOnlyTheModelBindingDrifted() {
        AgentDO drifted = builderAgent();
        drifted.setSysPrompt(builderAgentService.builderPrompt());
        drifted.setModelConfigId("model-legacy");
        when(agentMapper.selectOne(any())).thenReturn(drifted);

        builderAgentService.ensureBuilderAgent(USER_ID);

        verify(agentMapper).updateById(any(AgentDO.class));
        verify(agentMapper, never()).insert(any(AgentDO.class));
        assertThat(drifted.getModelConfigId()).isEmpty();
    }

    @Test
    void builderAgentServiceDoesNotWriteWhenTheExistingRowIsAlreadyCurrent() {
        AgentDO current = builderAgent();
        current.setSysPrompt(builderAgentService.builderPrompt());
        current.setModelConfigId("");
        when(agentMapper.selectOne(any())).thenReturn(current);

        AgentDO result = builderAgentService.ensureBuilderAgent(USER_ID);

        assertThat(result).isSameAs(current);
        verify(agentMapper, never()).updateById(any(AgentDO.class));
        verify(agentMapper, never()).insert(any(AgentDO.class));
    }

    @Test
    void builderAgentServiceRejectsBlankUserAndSkipsLookupForBlankFind() {
        assertThatThrownBy(() -> builderAgentService.ensureBuilderAgent("  "))
                .isInstanceOf(ServiceException.class)
                .hasMessage("应用构建用户不能为空");
        assertThat(builderAgentService.findBuilderAgent(null)).isNull();
        assertThat(builderAgentService.findBuilderAgent(" ")).isNull();
        verifyNoInteractions(agentMapper);
    }

    // ==================================================================
    // helpers
    // ==================================================================

    private AgentDO builderAgent() {
        return AgentDO.builder()
                .id(BUILDER_AGENT_ID)
                .userId(USER_ID)
                .name(AppConstants.BUILDER_AGENT_NAME)
                .description(AppConstants.BUILDER_AGENT_DESCRIPTION)
                .agentType(AppConstants.AGENT_TYPE_APP_BUILDER)
                .modelConfigId("")
                .sysPrompt("prompt")
                .deleted(0)
                .createTime(new Date(1_000L))
                .updateTime(new Date(1_000L))
                .build();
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

    private static List<Object> flattened(List<Object> values) {
        List<Object> all = new ArrayList<>();
        for (Object value : values) {
            if (value instanceof Collection<?> collection) {
                all.addAll(collection);
            } else {
                all.add(value);
            }
        }
        return all;
    }
}
