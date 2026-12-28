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
package com.hh.ai.config.sandbox;

import io.agentscope.core.state.AgentStateStore;
import io.agentscope.core.state.State;
import org.springframework.util.StringUtils;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Agent state store view scoped to one room (an App Studio app id or a chat room id).
 *
 * <p>AgentScope's sandbox state slot is derived from the configured isolation scope, not from
 * the workspace/app: with the default {@code USER} scope all apps of one user share a single
 * sandbox state and therefore the same {@code agentscope-sandbox-<uuid>} container name, while
 * each app mounts its own {@code output} directory. Prefixing the session slot with the room id
 * gives every room its own sandbox state and container, so different apps can run concurrently
 * without colliding on the Docker container name.
 *
 * <p>Only the dedicated sandbox state store uses this view; the shared underlying store stays
 * open because it also holds the agents' conversation state.
 */
public final class RoomScopedAgentStateStore implements AgentStateStore {

    private static final String ROOM_PREFIX = "room/";

    private final AgentStateStore delegate;
    private final String roomId;
    private final String sessionPrefix;

    public RoomScopedAgentStateStore(AgentStateStore delegate, String roomId) {
        if (delegate == null) {
            throw new IllegalArgumentException("delegate must not be null");
        }
        if (!StringUtils.hasText(roomId)) {
            throw new IllegalArgumentException("roomId must not be blank");
        }
        this.delegate = delegate;
        this.roomId = roomId;
        this.sessionPrefix = sessionPrefix(roomId);
    }

    /** Returns the underlying session-id prefix owned by {@code roomId}. */
    public static String sessionPrefix(String roomId) {
        return ROOM_PREFIX + roomId + "/";
    }

    /**
     * Deletes every sandbox state slot stored under {@code roomId}. Returns the number of
     * removed slots; failures are propagated to the caller so cleanup stays best-effort.
     */
    public static int clearRoom(AgentStateStore stateStore, String roomId) {
        if (stateStore == null || !StringUtils.hasText(roomId)) {
            return 0;
        }
        String prefix = sessionPrefix(roomId);
        Set<String> candidates = new LinkedHashSet<>();
        Set<String> sessions = stateStore.listSessionIds(null);
        if (sessions != null) {
            candidates.addAll(sessions);
        }
        int removed = 0;
        for (String sessionId : candidates) {
            if (sessionId != null && sessionId.startsWith(prefix)) {
                stateStore.delete(null, sessionId);
                removed++;
            }
        }
        return removed;
    }

    public String roomId() {
        return roomId;
    }

    private String scoped(String sessionId) {
        if (!StringUtils.hasText(sessionId)) {
            throw new IllegalArgumentException("sessionId must not be blank");
        }
        return sessionPrefix + sessionId;
    }

    @Override
    public void save(String userId, String sessionId, String stateKey, State state) {
        delegate.save(userId, scoped(sessionId), stateKey, state);
    }

    @Override
    public void save(String userId, String sessionId, String stateKey, List<? extends State> states) {
        delegate.save(userId, scoped(sessionId), stateKey, states);
    }

    @Override
    public <T extends State> Optional<T> get(String userId, String sessionId, String stateKey, Class<T> type) {
        return delegate.get(userId, scoped(sessionId), stateKey, type);
    }

    @Override
    public <T extends State> List<T> getList(String userId, String sessionId, String stateKey, Class<T> type) {
        return delegate.getList(userId, scoped(sessionId), stateKey, type);
    }

    @Override
    public boolean exists(String userId, String sessionId) {
        return delegate.exists(userId, scoped(sessionId));
    }

    @Override
    public void delete(String userId, String sessionId) {
        delegate.delete(userId, scoped(sessionId));
    }

    @Override
    public void delete(String userId, String sessionId, String stateKey) {
        delegate.delete(userId, scoped(sessionId), stateKey);
    }

    @Override
    public Set<String> listSessionIds(String userId) {
        Set<String> result = new LinkedHashSet<>();
        Set<String> sessions = delegate.listSessionIds(userId);
        if (sessions == null) {
            return result;
        }
        for (String sessionId : sessions) {
            if (sessionId != null && sessionId.startsWith(sessionPrefix)) {
                result.add(sessionId.substring(sessionPrefix.length()));
            }
        }
        return result;
    }

    @Override
    public void close() {
        // The delegate is the shared application state store; closing it would break other rooms.
    }
}
