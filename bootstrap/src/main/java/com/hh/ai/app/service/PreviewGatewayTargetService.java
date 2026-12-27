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

import com.hh.ai.app.dao.entity.AppPreviewDO;
import com.hh.ai.app.dao.entity.AppTemplatePreviewDO;
import com.hh.ai.app.dao.mapper.AppPreviewMapper;
import com.hh.ai.app.dao.mapper.AppTemplatePreviewMapper;
import com.hh.ai.app.enums.AppConstants;
import com.hh.ai.chat.dao.entity.ChatRoomDO;
import com.hh.ai.chat.dao.mapper.ChatRoomMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.regex.Pattern;

/**
 * 本地预览网关的内部预览目标解析：只按受信任的 ID 查询本机预览端口与状态。
 *
 * <p>解析顺序：先按应用（{@code t_chat_room.room_type=APP} + {@code t_app_preview}），
 * 再按应用模板预览（{@code t_app_template} + {@code t_app_template_preview}）。
 * 应用/模板不存在或已删除（软删除行不可见）时返回 {@code null}，由调用方转换为 404。
 * 仅返回 {@code hostPort}/{@code status}/{@code kind}，不返回任何凭据、路径或用户信息。</p>
 */
@Service
@RequiredArgsConstructor
public class PreviewGatewayTargetService {

    private static final Pattern SAFE_ID = Pattern.compile("^[A-Za-z0-9][A-Za-z0-9_-]{0,63}$");

    private final ChatRoomMapper chatRoomMapper;
    private final AppPreviewMapper appPreviewMapper;
    private final AppTemplateService templateService;
    private final AppTemplatePreviewMapper templatePreviewMapper;

    /**
     * 解析预览目标。
     *
     * @param rawId 应用 ID 或模板 ID（来自子域名标签）
     * @return 预览目标；ID 非法或应用/模板不存在时返回 {@code null}
     */
    public Target resolve(String rawId) {
        String id = rawId == null ? "" : rawId.trim();
        if (!SAFE_ID.matcher(id).matches()) {
            return null;
        }
        ChatRoomDO room = chatRoomMapper.selectById(id);
        if (room != null && AppConstants.ROOM_TYPE_APP.equals(room.getRoomType())) {
            AppPreviewDO preview = appPreviewMapper.selectById(id);
            return new Target(id,
                    preview == null ? null : preview.getHostPort(),
                    preview == null ? AppConstants.PREVIEW_STATUS_STOPPED : normalizeStatus(preview.getStatus()),
                    AppConstants.APP_KIND);
        }
        if (templateService.findTemplate(id) != null) {
            AppTemplatePreviewDO preview = templatePreviewMapper.selectById(id);
            return new Target(id,
                    preview == null ? null : preview.getHostPort(),
                    preview == null ? AppConstants.PREVIEW_STATUS_STOPPED : normalizeStatus(preview.getStatus()),
                    AppConstants.TEMPLATE_PREVIEW_KIND);
        }
        return null;
    }

    private static String normalizeStatus(String status) {
        return StringUtils.hasText(status) ? status : AppConstants.PREVIEW_STATUS_STOPPED;
    }

    /**
     * 预览目标。
     *
     * @param id      应用 ID 或模板 ID
     * @param hostPort 宿主端口；预览未分配端口时为 {@code null}
     * @param status   预览状态（RUNNING/STARTING/STOPPED/ERROR）
     * @param kind     受管资源类型：{@code app} 或 {@code template-preview}
     */
    public record Target(String id, Integer hostPort, String status, String kind) {
    }
}
