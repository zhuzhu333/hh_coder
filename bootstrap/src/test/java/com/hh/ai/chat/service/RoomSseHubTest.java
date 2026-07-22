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
package com.hh.ai.chat.service;

import com.hh.ai.chat.controller.vo.GraphNodeResponse;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class RoomSseHubTest {

    @Test
    void emitPublishesServerSentEventToRoomStream() {
        RoomSseHub hub = new RoomSseHub();
        var next = hub.stream("room-1").next();

        hub.emit("room-1", new GraphNodeResponse("text_delta", "agent-1", "Planner", Map.of("text", "hi")));

        var event = next.block(Duration.ofSeconds(1));
        assertThat(event).isNotNull();
        assertThat(event.event()).isEqualTo("text_delta");
        assertThat(event.data().agentId()).isEqualTo("agent-1");
    }
}
