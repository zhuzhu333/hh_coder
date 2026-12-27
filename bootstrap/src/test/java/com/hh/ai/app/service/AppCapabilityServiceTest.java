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
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import com.hh.ai.agent.mcp.dao.entity.McpConfigDO;
import com.hh.ai.agent.mcp.dao.mapper.McpConfigMapper;
import com.hh.ai.agent.skill.dao.entity.SkillPackageDO;
import com.hh.ai.agent.skill.dao.mapper.SkillPackageMapper;
import com.hh.ai.app.controller.vo.AppCapabilitySnapshot;
import com.hh.ai.app.controller.vo.AppCapabilitySnapshot.CapabilityItem;
import com.hh.ai.framework.exception.ClientException;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Skill / MCP mount validation and snapshot (de)serialization ({@link AppCapabilityService}):
 * ownership/enabled/deleted-scoped lookups, requested order + dedupe, A020016/A020017 rejection
 * and the null-when-empty snapshot contract.
 */
class AppCapabilityServiceTest {

    private static final String USER_ID = "user-1";

    private SkillPackageMapper skillPackageMapper;
    private McpConfigMapper mcpConfigMapper;
    private AppCapabilityService service;

    @BeforeEach
    void setUp() {
        initTableInfo(SkillPackageDO.class, McpConfigDO.class);
        skillPackageMapper = mock(SkillPackageMapper.class);
        mcpConfigMapper = mock(McpConfigMapper.class);
        when(skillPackageMapper.selectList(any())).thenReturn(List.of());
        when(mcpConfigMapper.selectList(any())).thenReturn(List.of());
        service = new AppCapabilityService(skillPackageMapper, mcpConfigMapper);
    }

    @Test
    void resolveReturnsAnOrderedSnapshotWithNamesAndDeduplicatesRequestedIds() {
        when(skillPackageMapper.selectList(any())).thenReturn(List.of(
                skill("skill-1", "旅行地图"),
                skill("skill-2", "图表助手")));
        when(mcpConfigMapper.selectList(any())).thenReturn(List.of(
                mcp("mcp-1", "行情"),
                mcp("mcp-2", "搜索")));

        AppCapabilitySnapshot snapshot = service.resolve(USER_ID,
                Arrays.asList(" skill-2 ", "skill-1", "skill-2", "", null),
                Arrays.asList("mcp-2", "mcp-1", "mcp-2"));

        assertThat(snapshot.getSkills()).extracting(CapabilityItem::getId).containsExactly("skill-2", "skill-1");
        assertThat(snapshot.getSkills()).extracting(CapabilityItem::getName).containsExactly("图表助手", "旅行地图");
        assertThat(snapshot.getMcpConfigs()).extracting(CapabilityItem::getId).containsExactly("mcp-2", "mcp-1");
        assertThat(snapshot.getMcpConfigs()).extracting(CapabilityItem::getName).containsExactly("搜索", "行情");

        // both lookups are scoped to the owner and the enabled / not-deleted rows
        QuerySnapshot skillQuery = captureSkillQuery();
        assertThat(skillQuery.sql()).contains("id IN", "user_id =", "enabled =", "deleted =");
        assertThat(skillQuery.values()).contains(USER_ID, 1, 0, "skill-1", "skill-2");
        QuerySnapshot mcpQuery = captureMcpQuery();
        assertThat(mcpQuery.sql()).contains("id IN", "user_id =", "enabled =", "deleted =");
        assertThat(mcpQuery.values()).contains(USER_ID, 1, 0, "mcp-1", "mcp-2");
    }

    @Test
    void resolveWithEmptyOrNullListsNeverTouchesTheDatabase() {
        AppCapabilitySnapshot snapshot = service.resolve(USER_ID, null, List.of());

        assertThat(snapshot.getSkills()).isEmpty();
        assertThat(snapshot.getMcpConfigs()).isEmpty();
        verifyNoInteractions(skillPackageMapper, mcpConfigMapper);
        assertThat(service.skillIds(snapshot)).isEmpty();
        assertThat(service.mcpConfigIds(snapshot)).isEmpty();
        assertThat(service.toJson(snapshot)).isNull();
    }

    @Test
    void resolveRejectsMissingDisabledOrForeignSkillsWithA020016() {
        // the ownership/enabled/deleted query only returns skill-1: skill-2 is unavailable
        when(skillPackageMapper.selectList(any())).thenReturn(List.of(skill("skill-1", "可用技能")));

        assertThatThrownBy(() -> service.resolve(USER_ID, List.of("skill-1", "skill-2"), List.of()))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> {
                    assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020016");
                    assertThat(((ClientException) ex).getErrorMessage()).isEqualTo("所选 Skill 不存在、已停用或无权访问");
                });
        // a disabled / deleted / foreign skill is filtered out by the query -> same error
        when(skillPackageMapper.selectList(any())).thenReturn(List.of());
        assertThatThrownBy(() -> service.resolve(USER_ID, List.of("skill-disabled"), List.of()))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020016"));
        verifyNoInteractions(mcpConfigMapper);
    }

    @Test
    void resolveRejectsMissingDisabledOrForeignMcpConfigsWithA020017() {
        when(skillPackageMapper.selectList(any())).thenReturn(List.of(skill("skill-1", "可用技能")));
        when(mcpConfigMapper.selectList(any())).thenReturn(List.of(mcp("mcp-1", "可用 MCP")));

        assertThatThrownBy(() -> service.resolve(USER_ID, List.of("skill-1"), List.of("mcp-1", "mcp-2")))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> {
                    assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020017");
                    assertThat(((ClientException) ex).getErrorMessage())
                            .isEqualTo("所选 MCP 配置不存在、已停用或无权访问");
                });
        when(mcpConfigMapper.selectList(any())).thenReturn(List.of());
        assertThatThrownBy(() -> service.resolve(USER_ID, List.of(), List.of("mcp-disabled")))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020017"));
    }

    @Test
    void toJsonAndParseSnapshotRoundTripAndNormalizeNothingMountedToNull() {
        AppCapabilitySnapshot snapshot = AppCapabilitySnapshot.builder()
                .skills(List.of(CapabilityItem.builder().id("skill-1").name("旅行地图").build()))
                .mcpConfigs(List.of(CapabilityItem.builder().id("mcp-1").name("行情").build()))
                .build();

        String json = service.toJson(snapshot);

        assertThat(json).contains("\"skills\"").contains("\"mcpConfigs\"")
                .contains("\"id\":\"skill-1\"").contains("\"name\":\"行情\"");
        AppCapabilitySnapshot parsed = service.parseSnapshot(json);
        assertThat(parsed).isEqualTo(snapshot);
        assertThat(service.skillIds(parsed)).containsExactly("skill-1");
        assertThat(service.mcpConfigIds(parsed)).containsExactly("mcp-1");

        // "nothing mounted" is represented as null everywhere
        assertThat(service.toJson(null)).isNull();
        assertThat(service.toJson(AppCapabilitySnapshot.builder().skills(List.of()).mcpConfigs(List.of()).build()))
                .isNull();
        assertThat(service.parseSnapshot(null)).isNull();
        assertThat(service.parseSnapshot("   ")).isNull();
        assertThat(service.parseSnapshot("{\"skills\":[],\"mcpConfigs\":[]}")).isNull();
        assertThat(service.parseSnapshot("{not-json")).isNull();
        assertThat(service.parseSnapshot("null")).isNull();
    }

    @Test
    void idExtractionHelpersAreNullSafe() {
        assertThat(service.skillIds(null)).isEmpty();
        assertThat(service.mcpConfigIds(null)).isEmpty();

        AppCapabilitySnapshot skillsOnly = AppCapabilitySnapshot.builder()
                .skills(List.of(CapabilityItem.builder().id("skill-1").name("A").build()))
                .build();
        assertThat(service.skillIds(skillsOnly)).containsExactly("skill-1");
        assertThat(service.mcpConfigIds(skillsOnly)).isEmpty();
    }

    @Test
    void normalizeIdsTrimsDropsBlankAndDeduplicatesPreservingOrder() {
        assertThat(AppCapabilityService.normalizeIds(null)).isEmpty();
        assertThat(AppCapabilityService.normalizeIds(List.of())).isEmpty();
        assertThat(AppCapabilityService.normalizeIds(Arrays.asList(" b ", "a", "b", "  ", null, "c")))
                .containsExactly("b", "a", "c");
    }

    private static SkillPackageDO skill(String id, String name) {
        return SkillPackageDO.builder().id(id).userId(USER_ID).name(name).enabled(1).deleted(0).build();
    }

    private static McpConfigDO mcp(String id, String name) {
        return McpConfigDO.builder().id(id).userId(USER_ID).name(name).enabled(1).deleted(0).build();
    }

    private QuerySnapshot captureSkillQuery() {
        org.mockito.ArgumentCaptor<Wrapper> captor = org.mockito.ArgumentCaptor.forClass(Wrapper.class);
        verify(skillPackageMapper).selectList(captor.capture());
        return QuerySnapshot.of(captor.getValue());
    }

    private QuerySnapshot captureMcpQuery() {
        org.mockito.ArgumentCaptor<Wrapper> captor = org.mockito.ArgumentCaptor.forClass(Wrapper.class);
        verify(mcpConfigMapper).selectList(captor.capture());
        return QuerySnapshot.of(captor.getValue());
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

    private static void initTableInfo(Class<?>... entities) {
        MybatisConfiguration configuration = new MybatisConfiguration();
        for (Class<?> entity : entities) {
            if (TableInfoHelper.getTableInfo(entity) == null) {
                TableInfoHelper.initTableInfo(new MapperBuilderAssistant(configuration, ""), entity);
            }
        }
    }

    /** Captured SQL segment and flattened parameter values of one lambda query wrapper. */
    private record QuerySnapshot(String sql, List<Object> values) {

        private static QuerySnapshot of(Wrapper<?> wrapper) {
            String sql = wrapper.getSqlSegment();
            List<Object> raw = wrapper instanceof AbstractWrapper<?, ?, ?> abstractWrapper
                    ? new ArrayList<>(abstractWrapper.getParamNameValuePairs().values())
                    : List.of();
            return new QuerySnapshot(sql, flattened(raw));
        }
    }
}
