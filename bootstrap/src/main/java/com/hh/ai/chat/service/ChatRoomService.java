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

import com.hh.ai.chat.controller.request.ChatInterruptRequest;
import com.hh.ai.chat.controller.request.ChatRoomAgentsRequest;
import com.hh.ai.chat.controller.request.ChatRoomCreateRequest;
import com.hh.ai.chat.controller.request.ChatSendRequest;
import com.hh.ai.chat.controller.vo.ChatMessageVO;
import com.hh.ai.chat.controller.vo.ChatRoomVO;
import com.hh.ai.chat.controller.vo.GraphNodeResponse;
import org.springframework.http.codec.ServerSentEvent;
import reactor.core.publisher.Flux;

import java.util.List;

public interface ChatRoomService {

    List<ChatRoomVO> listRooms();

    String create(ChatRoomCreateRequest request);

    void updateAgents(String roomId, ChatRoomAgentsRequest request);

    List<ChatMessageVO> listMessages(String roomId);

    String send(String roomId, ChatSendRequest request);

    void clearMessages(String roomId);

    void deleteRoom(String roomId);

    Flux<ServerSentEvent<GraphNodeResponse>> stream(String roomId);

    void warmup(String roomId);

    void interrupt(String roomId, ChatInterruptRequest request);
}
