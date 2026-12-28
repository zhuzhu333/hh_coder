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

import io.agentscope.core.message.Base64Source;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.ImageBlock;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolResultMessage;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.message.UserMessage;
import io.agentscope.extensions.model.openai.dto.OpenAIContentPart;
import io.agentscope.extensions.model.openai.dto.OpenAIMessage;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ToolImageChatFormatterTest {

    @Test
    void movesToolResultImageIntoFollowUpUserMessage() {
        ToolResultBlock block = resultBlock("call_1", "{\"ok\":true}", true);
        ToolResultMessage message = new ToolResultMessage(List.of(block));

        List<OpenAIMessage> formatted = new ToolImageChatFormatter().format(List.of(message));

        assertThat(formatted).hasSize(2);
        OpenAIMessage toolMessage = formatted.get(0);
        assertThat(toolMessage.getRole()).isEqualTo("tool");
        assertThat(toolMessage.getToolCallId()).isEqualTo("call_1");
        assertThat(toolMessage.getContentAsString()).isEqualTo("{\"ok\":true}");
        OpenAIMessage userMessage = formatted.get(1);
        assertThat(userMessage.getRole()).isEqualTo("user");
        List<OpenAIContentPart> parts = userMessage.getContentAsList();
        assertThat(parts).hasSize(2);
        assertThat(parts.get(0).getType()).isEqualTo("text");
        assertThat(parts.get(1).getType()).isEqualTo("image_url");
        assertThat(parts.get(1).getImageUrl().getUrl()).startsWith("data:image/png;base64,");
    }

    @Test
    void keepsTextOnlyToolResultUnchanged() {
        ToolResultBlock block = resultBlock("call_1", "{\"ok\":false}", false);
        ToolResultMessage message = new ToolResultMessage(List.of(block));

        List<OpenAIMessage> formatted = new ToolImageChatFormatter().format(List.of(message));

        assertThat(formatted).hasSize(1);
        assertThat(formatted.get(0).getRole()).isEqualTo("tool");
        assertThat(formatted.get(0).getContentAsString()).isEqualTo("{\"ok\":false}");
    }

    @Test
    void insertsSingleUserMessageAfterConsecutiveToolMessages() {
        ToolResultMessage first = new ToolResultMessage(List.of(resultBlock("call_1", "first", true)));
        ToolResultMessage second = new ToolResultMessage(List.of(resultBlock("call_2", "second", true)));

        List<OpenAIMessage> formatted = new ToolImageChatFormatter().format(List.of(first, second));

        assertThat(formatted).extracting(OpenAIMessage::getRole)
                .containsExactly("tool", "tool", "user");
        assertThat(formatted.get(2).getContentAsList()).hasSize(3);
    }

    @Test
    void keepsOnlyTheMostRecentToolImages() {
        ToolResultMessage first = new ToolResultMessage(List.of(resultBlock("call_1", "first", true)));
        ToolResultMessage second = new ToolResultMessage(List.of(resultBlock("call_2", "second", true)));
        ToolResultMessage third = new ToolResultMessage(List.of(resultBlock("call_3", "third", true)));

        List<OpenAIMessage> formatted = new ToolImageChatFormatter(2).format(List.of(first, second, third));

        assertThat(formatted).extracting(OpenAIMessage::getRole)
                .containsExactly("tool", "tool", "tool", "user");
        List<OpenAIContentPart> parts = formatted.get(3).getContentAsList();
        assertThat(parts).hasSize(3);
        assertThat(parts.get(0).getType()).isEqualTo("text");
        assertThat(parts.get(1).getType()).isEqualTo("image_url");
        assertThat(parts.get(2).getType()).isEqualTo("image_url");
    }

    @Test
    void defaultFormatterKeepsAtMostTwoToolImages() {
        ToolResultMessage first = new ToolResultMessage(List.of(resultBlock("call_1", "a", true)));
        ToolResultMessage second = new ToolResultMessage(List.of(resultBlock("call_2", "b", true)));
        ToolResultMessage third = new ToolResultMessage(List.of(resultBlock("call_3", "c", true)));

        List<OpenAIMessage> formatted = new ToolImageChatFormatter().format(List.of(
                first, new UserMessage("继续"), second, new UserMessage("继续"), third));

        long imageMessages = formatted.stream()
                .filter(message -> "user".equals(message.getRole()))
                .filter(message -> message.getContent() instanceof List<?> parts && parts.size() > 1)
                .filter(message -> ((OpenAIContentPart) ((List<?>) message.getContent()).get(0)).getText() != null)
                .count();
        assertThat(imageMessages).isEqualTo(2);
    }

    private static ToolResultBlock resultBlock(String callId, String text, boolean withImage) {
        List<ContentBlock> output = new java.util.ArrayList<>();
        output.add(TextBlock.builder().text(text).build());
        if (withImage) {
            output.add(ImageBlock.builder()
                    .source(Base64Source.builder().mediaType("image/png").data("aGVsbG8=").build())
                    .build());
        }
        return ToolResultBlock.builder()
                .id(callId)
                .name("app_screenshot")
                .state(ToolResultState.SUCCESS)
                .output(output)
                .build();
    }
}
