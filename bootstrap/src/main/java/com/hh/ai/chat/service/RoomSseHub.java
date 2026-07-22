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
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class RoomSseHub {

    private final Map<String, Sinks.Many<ServerSentEvent<GraphNodeResponse>>> sinks = new ConcurrentHashMap<>();

    public Flux<ServerSentEvent<GraphNodeResponse>> stream(String roomId) {
        return sink(roomId).asFlux();
    }

    public void emit(String roomId, GraphNodeResponse response) {
        sink(roomId).tryEmitNext(ServerSentEvent.builder(response).event(response.type()).build());
    }

    public void complete(String roomId) {
        Sinks.Many<ServerSentEvent<GraphNodeResponse>> sink = sinks.remove(roomId);
        if (sink != null) {
            sink.tryEmitComplete();
        }
    }

    private Sinks.Many<ServerSentEvent<GraphNodeResponse>> sink(String roomId) {
        return sinks.computeIfAbsent(roomId, ignored -> Sinks.many().multicast().onBackpressureBuffer());
    }
}
