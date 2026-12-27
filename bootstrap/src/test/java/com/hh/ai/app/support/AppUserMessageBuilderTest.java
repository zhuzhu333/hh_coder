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
package com.hh.ai.app.support;

import com.hh.ai.app.model.AttachmentPayload;
import io.agentscope.core.message.Base64Source;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.ImageBlock;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.UserMessage;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Pure multimodal {@link UserMessage} construction ({@link AppUserMessageBuilder}): prompt-only
 * runs stay a single text block; runs with uploaded images produce TextBlock(prompt + image
 * note) followed by one ImageBlock(Base64Source) per image in request order.
 */
class AppUserMessageBuilderTest {

    @Test
    void buildWithoutImagesProducesASingleTextBlockCarryingThePrompt() {
        UserMessage message = AppUserMessageBuilder.build("做一个待办应用", List.of());

        assertThat(message.getRole()).isEqualTo(MsgRole.USER);
        List<ContentBlock> blocks = message.getContent();
        assertThat(blocks).hasSize(1);
        assertThat(blocks.get(0)).isInstanceOf(TextBlock.class);
        assertThat(((TextBlock) blocks.get(0)).getText()).isEqualTo("做一个待办应用");

        // null payload list behaves like an empty one
        UserMessage nullList = AppUserMessageBuilder.build("另一个需求", null);
        assertThat(nullList.getContent()).hasSize(1);
        assertThat(((TextBlock) nullList.getContent().get(0)).getText()).isEqualTo("另一个需求");
    }

    @Test
    void buildWithImagesProducesTextGuideThenBase64ImageBlocksInRequestOrder() {
        byte[] png = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x01};
        byte[] jpeg = new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0x02};

        UserMessage message = AppUserMessageBuilder.build("参考两张图做一个页面", List.of(
                new AttachmentPayload("参考图.png", "image/png", png),
                new AttachmentPayload("second.jpg", "image/jpeg", jpeg)));

        assertThat(message.getRole()).isEqualTo(MsgRole.USER);
        List<ContentBlock> blocks = message.getContent();
        assertThat(blocks).hasSize(3);

        // first block: original prompt + a deterministic note naming the images
        assertThat(blocks.get(0)).isInstanceOf(TextBlock.class);
        String text = ((TextBlock) blocks.get(0)).getText();
        assertThat(text).startsWith("参考两张图做一个页面");
        assertThat(text)
                .contains("【参考图片】")
                .contains("2 张")
                .contains("参考图.png")
                .contains("second.jpg")
                .contains("/workspace/output");

        // remaining blocks: one Base64 ImageBlock per image, in the same order
        ImageBlock firstImage = (ImageBlock) blocks.get(1);
        assertThat(firstImage.getSource()).isInstanceOf(Base64Source.class);
        Base64Source firstSource = (Base64Source) firstImage.getSource();
        assertThat(firstSource.getMediaType()).isEqualTo("image/png");
        assertThat(firstSource.getData()).isEqualTo(Base64.getEncoder().encodeToString(png));

        ImageBlock secondImage = (ImageBlock) blocks.get(2);
        Base64Source secondSource = (Base64Source) secondImage.getSource();
        assertThat(secondSource.getMediaType()).isEqualTo("image/jpeg");
        assertThat(secondSource.getData()).isEqualTo(Base64.getEncoder().encodeToString(jpeg));
    }

    @Test
    void buildToleratesNullPromptNullBytesAndMissingMimeType() {
        UserMessage message = AppUserMessageBuilder.build(null, List.of(
                new AttachmentPayload(null, null, null)));

        List<ContentBlock> blocks = message.getContent();
        assertThat(blocks).hasSize(2);
        String text = ((TextBlock) blocks.get(0)).getText();
        assertThat(text).startsWith("【参考图片】").contains("1 张").contains("图片");

        Base64Source source = (Base64Source) ((ImageBlock) blocks.get(1)).getSource();
        assertThat(source.getMediaType()).isEqualTo("image/png");
        assertThat(source.getData()).isEqualTo("");
    }

    @Test
    void withImageNoteIsPlainTextAndKeepsThePromptUntouched() {
        String prompt = "把界面改成深色主题";

        String note = AppUserMessageBuilder.withImageNote(prompt, List.of(
                new AttachmentPayload("a.png", "image/png", "x".getBytes(StandardCharsets.UTF_8))));

        assertThat(note).isEqualTo(prompt + "\n\n" + AppUserMessageBuilder.withImageNote("", List.of(
                new AttachmentPayload("a.png", "image/png", "x".getBytes(StandardCharsets.UTF_8)))));
        assertThat(note).startsWith(prompt + "\n\n【参考图片】");
    }
}
