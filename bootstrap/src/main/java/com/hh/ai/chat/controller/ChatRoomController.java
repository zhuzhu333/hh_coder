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

import com.hh.ai.chat.controller.request.ChatInterruptRequest;
import com.hh.ai.chat.controller.request.ChatRoomAgentsRequest;
import com.hh.ai.chat.controller.request.ChatRoomCreateRequest;
import com.hh.ai.chat.controller.request.ChatSendRequest;
import com.hh.ai.chat.controller.vo.ChatMessageVO;
import com.hh.ai.chat.controller.vo.ChatRoomVO;
import com.hh.ai.chat.controller.vo.GraphNodeResponse;
import com.hh.ai.chat.service.ChatRoomService;
import com.hh.ai.framework.convention.Result;
import com.hh.ai.framework.exception.AbstractException;
import com.hh.ai.framework.web.Results;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Map;

@RestController
@RequiredArgsConstructor
public class ChatRoomController {

    private final ChatRoomService chatRoomService;

    @GetMapping("/chat-rooms")
    public Result<List<ChatRoomVO>> list() {
        return Results.success(chatRoomService.listRooms());
    }

    @PostMapping("/chat-rooms")
    public Result<String> create(@RequestBody ChatRoomCreateRequest request) {
        return Results.success(chatRoomService.create(request));
    }

    @PutMapping("/chat-rooms/{id}/agents")
    public Result<Void> updateAgents(@PathVariable String id, @RequestBody ChatRoomAgentsRequest request) {
        chatRoomService.updateAgents(id, request);
        return Results.success();
    }

    @GetMapping("/chat-rooms/{id}/messages")
    public Result<List<ChatMessageVO>> messages(@PathVariable String id) {
        return Results.success(chatRoomService.listMessages(id));
    }

    @PostMapping("/chat-rooms/{id}/messages")
    public Result<String> send(@PathVariable String id, @RequestBody ChatSendRequest request) {
        return Results.success(chatRoomService.send(id, request));
    }

    @DeleteMapping("/chat-rooms/{id}/messages")
    public Result<Void> clearMessages(@PathVariable String id) {
        chatRoomService.clearMessages(id);
        return Results.success();
    }

    @DeleteMapping("/chat-rooms/{id}")
    public Result<Void> deleteRoom(@PathVariable String id) {
        chatRoomService.deleteRoom(id);
        return Results.success();
    }

    @GetMapping(value = "/chat-rooms/{id}/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<GraphNodeResponse>> stream(@PathVariable String id) {
        try {
            return chatRoomService.stream(id).onErrorResume(ex -> Flux.just(errorEvent(ex)));
        } catch (Exception ex) {
            return Flux.just(errorEvent(ex));
        }
    }

    @PostMapping("/chat-rooms/{id}/warmup")
    public Result<Void> warmup(@PathVariable String id) {
        chatRoomService.warmup(id);
        return Results.success();
    }

    @PostMapping("/chat-rooms/{id}/interrupt")
    public Result<Void> interrupt(@PathVariable String id, @RequestBody ChatInterruptRequest request) {
        chatRoomService.interrupt(id, request);
        return Results.success();
    }

    private ServerSentEvent<GraphNodeResponse> errorEvent(Throwable ex) {
        String message = ex instanceof AbstractException abstractException
                ? abstractException.getErrorMessage()
                : "SSE stream failed";
        return ServerSentEvent.builder(new GraphNodeResponse("error", "", "", Map.of("message", message)))
                .event("error")
                .build();
    }
}
