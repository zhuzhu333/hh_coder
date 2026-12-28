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
package com.hh.ai.model.config;

import io.agentscope.core.message.Msg;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.extensions.model.openai.dto.OpenAIContentPart;
import io.agentscope.extensions.model.openai.dto.OpenAIMessage;
import io.agentscope.extensions.model.openai.formatter.OpenAIChatFormatter;

import java.util.ArrayList;
import java.util.List;

/**
 * OpenAI-compatible chat formatter that keeps media out of {@code tool} messages.
 *
 * <p>The OpenAI Chat Completions API only accepts text parts for the {@code tool} role, while
 * user messages accept {@code image_url} parts. AgentScope places tool-result images directly
 * in the tool message; this formatter strips them from the tool message and appends a
 * follow-up user message carrying the images after the tool-message run, so vision models can
 * see screenshots returned by tools on standard OpenAI-compatible endpoints.
 */
public class ToolImageChatFormatter extends OpenAIChatFormatter {

    private static final int DEFAULT_MAX_TOOL_IMAGES = 2;
    private static final String IMAGE_CAPTION =
            "以下图片来自上一条工具结果（应用预览截图），请直接查看图片内容进行视觉核对。";
    private static final String EMPTY_TOOL_TEXT = "工具返回了图片，图片见紧随其后的用户消息。";

    private final int maxToolImages;

    public ToolImageChatFormatter() {
        this(DEFAULT_MAX_TOOL_IMAGES);
    }

    public ToolImageChatFormatter(int maxToolImages) {
        this.maxToolImages = Math.max(1, maxToolImages);
    }

    @Override
    protected List<OpenAIMessage> doFormat(List<Msg> msgs) {
        return relocateToolMedia(super.doFormat(msgs), maxToolImages);
    }

    @Override
    protected List<OpenAIMessage> doFormat(List<Msg> msgs, GenerateOptions options) {
        return relocateToolMedia(super.doFormat(msgs, options), maxToolImages);
    }

    private static List<OpenAIMessage> relocateToolMedia(List<OpenAIMessage> messages, int maxToolImages) {
        if (messages == null || messages.isEmpty()) {
            return messages;
        }
        List<OpenAIMessage> relocated = new ArrayList<>(messages.size() + 2);
        List<OpenAIContentPart> pendingMedia = new ArrayList<>();
        for (OpenAIMessage message : messages) {
            if (!"tool".equals(message.getRole())) {
                flushPendingMedia(relocated, pendingMedia);
                relocated.add(message);
                continue;
            }
            Object content = message.getContent();
            if (!(content instanceof List<?> rawParts)) {
                relocated.add(message);
                continue;
            }
            StringBuilder text = new StringBuilder();
            List<OpenAIContentPart> media = new ArrayList<>();
            for (Object raw : rawParts) {
                if (!(raw instanceof OpenAIContentPart part)) {
                    continue;
                }
                if (isMedia(part)) {
                    media.add(part);
                } else if (part.getText() != null) {
                    text.append(part.getText());
                }
            }
            if (media.isEmpty()) {
                relocated.add(message);
                continue;
            }
            pendingMedia.addAll(media);
            relocated.add(OpenAIMessage.builder()
                    .role("tool")
                    .toolCallId(message.getToolCallId())
                    .name(message.getName())
                    .content(text.length() == 0 ? EMPTY_TOOL_TEXT : text.toString())
                    .build());
        }
        flushPendingMedia(relocated, pendingMedia);
        return pruneOlderToolImages(relocated, maxToolImages);
    }

    /**
     * Keeps only the most recent tool-origin image messages; older ones are dropped so
     * screenshots do not accumulate in every model request. The corresponding tool result
     * text (with artifact path) remains in the conversation.
     */
    private static List<OpenAIMessage> pruneOlderToolImages(List<OpenAIMessage> messages, int maxToolImages) {
        int totalImages = 0;
        for (OpenAIMessage message : messages) {
            totalImages += imagePartCount(message);
        }
        if (totalImages <= maxToolImages) {
            return messages;
        }
        int toRemove = totalImages - maxToolImages;
        List<OpenAIMessage> pruned = new ArrayList<>(messages.size());
        for (OpenAIMessage message : messages) {
            int images = imagePartCount(message);
            if (images == 0 || toRemove == 0) {
                pruned.add(message);
                continue;
            }
            List<OpenAIContentPart> parts = new ArrayList<>(message.getContentAsList());
            int removeHere = Math.min(toRemove, images);
            // parts[0] is the caption; remove the oldest image parts right after it.
            parts.subList(1, 1 + removeHere).clear();
            toRemove -= removeHere;
            if (parts.size() > 1) {
                pruned.add(OpenAIMessage.builder().role("user").content(parts).build());
            }
            // A caption-only message is dropped entirely; the tool result text still has the path.
        }
        return pruned;
    }

    private static int imagePartCount(OpenAIMessage message) {
        if (!"user".equals(message.getRole())) {
            return 0;
        }
        if (!(message.getContent() instanceof List<?> parts) || parts.isEmpty()) {
            return 0;
        }
        if (!(parts.get(0) instanceof OpenAIContentPart first) || !IMAGE_CAPTION.equals(first.getText())) {
            return 0;
        }
        int count = 0;
        for (int i = 1; i < parts.size(); i++) {
            if (parts.get(i) instanceof OpenAIContentPart part && isMedia(part)) {
                count++;
            }
        }
        return count;
    }

    private static boolean isMedia(OpenAIContentPart part) {
        if (part.getImageUrl() != null || part.getInputAudio() != null || part.getVideoUrl() != null) {
            return true;
        }
        return !"text".equals(part.getType()) && part.getText() == null;
    }

    private static void flushPendingMedia(List<OpenAIMessage> target, List<OpenAIContentPart> media) {
        if (media.isEmpty()) {
            return;
        }
        List<OpenAIContentPart> parts = new ArrayList<>(media.size() + 1);
        parts.add(OpenAIContentPart.text(IMAGE_CAPTION));
        parts.addAll(media);
        target.add(OpenAIMessage.builder().role("user").content(parts).build());
        media.clear();
    }
}
