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
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.UserMessage;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * Builds the multimodal {@link UserMessage} of an app run from the prompt and the uploaded
 * reference images.
 *
 * <p>Pure logic (no Spring/DB/IO) so the exact block layout is unit-testable: one
 * {@link TextBlock} carrying the prompt plus a short image note, followed by one
 * {@link ImageBlock} with a {@code Base64Source} per image in request order.
 */
public final class AppUserMessageBuilder {

    private AppUserMessageBuilder() {
    }

    public static UserMessage build(String prompt, List<AttachmentPayload> images) {
        List<ContentBlock> blocks = new ArrayList<>();
        String text = prompt == null ? "" : prompt;
        if (images == null || images.isEmpty()) {
            blocks.add(TextBlock.builder().text(text).build());
            return new UserMessage(blocks);
        }
        blocks.add(TextBlock.builder().text(withImageNote(text, images)).build());
        for (AttachmentPayload image : images) {
            if (image == null) {
                continue;
            }
            byte[] bytes = image.bytes() == null ? new byte[0] : image.bytes();
            String mimeType = StringUtils.hasText(image.mimeType()) ? image.mimeType() : "image/png";
            blocks.add(ImageBlock.builder()
                    .source(Base64Source.builder()
                            .mediaType(mimeType)
                            .data(Base64.getEncoder().encodeToString(bytes))
                            .build())
                    .build());
        }
        return new UserMessage(blocks);
    }

    /**
     * Appends a deterministic note naming the uploaded images so a text-only log of the prompt
     * still records what the user attached. The files live outside {@code output} and are only
     * model input, never app resources.
     */
    static String withImageNote(String prompt, List<AttachmentPayload> images) {
        List<String> names = new ArrayList<>();
        for (AttachmentPayload image : images) {
            if (image == null) {
                continue;
            }
            String name = StringUtils.hasText(image.fileName()) ? image.fileName().trim() : "图片";
            names.add(name);
        }
        int count = names.size();
        String note = "【参考图片】用户本轮上传了 " + count + " 张参考图片："
                + String.join("、", names)
                + "。请结合图片内容理解用户需求；图片仅作为需求参考，位于 /workspace/output 之外，"
                + "不要在生成的应用中引用这些临时图片路径。";
        if (!StringUtils.hasText(prompt)) {
            return note;
        }
        return prompt + "\n\n" + note;
    }
}
