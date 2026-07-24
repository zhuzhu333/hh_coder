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
package com.hh.ai.chat.controller;

import com.hh.ai.chat.controller.vo.GraphNodeResponse;
import com.hh.ai.chat.service.ChatRoomService;
import com.hh.ai.framework.exception.ClientException;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ChatRoomControllerTest {

    @Test
    void streamReturnsSseErrorEventWhenServiceFailsBeforeFluxIsCreated() {
        ChatRoomService chatRoomService = mock(ChatRoomService.class);
        when(chatRoomService.stream("room-1")).thenThrow(new ClientException("Chat room does not exist"));
        ChatRoomController controller = new ChatRoomController(chatRoomService);

        var event = controller.stream("room-1").blockFirst();

        assertThat(event).isNotNull();
        assertThat(event.event()).isEqualTo("error");
        GraphNodeResponse data = event.data();
        assertThat(data).isNotNull();
        assertThat(data.type()).isEqualTo("error");
        @SuppressWarnings("unchecked")
        Map<String, Object> payload = (Map<String, Object>) data.payload();
        assertThat(payload).containsEntry("message", "Chat room does not exist");
    }

    @Test
    void clearMessagesDelegatesToChatRoomService() {
        ChatRoomService chatRoomService = mock(ChatRoomService.class);
        ChatRoomController controller = new ChatRoomController(chatRoomService);

        controller.clearMessages("room-1");

        verify(chatRoomService).clearMessages("room-1");
    }

    @Test
    void warmupDelegatesToChatRoomService() {
        ChatRoomService chatRoomService = mock(ChatRoomService.class);
        ChatRoomController controller = new ChatRoomController(chatRoomService);

        controller.warmup("room-1");

        verify(chatRoomService).warmup("room-1");
    }
}
