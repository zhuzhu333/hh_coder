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
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RoomScopedAgentStateStoreTest {

    private static final String SLOT = "sandbox/user/agent-1/user-1";
    private static final String STATE_KEY = "_sandbox_state";

    @Test
    void roomsUseIndependentSandboxSlots() {
        InMemoryStateStore delegate = new InMemoryStateStore();
        RoomScopedAgentStateStore appA = new RoomScopedAgentStateStore(delegate, "app-a");
        RoomScopedAgentStateStore appB = new RoomScopedAgentStateStore(delegate, "app-b");

        appA.save(null, SLOT, STATE_KEY, new TestState("session-a"));

        assertThat(appA.get(null, SLOT, STATE_KEY, TestState.class))
                .contains(new TestState("session-a"));
        assertThat(appB.get(null, SLOT, STATE_KEY, TestState.class)).isEmpty();
        assertThat(appA.listSessionIds(null)).containsExactly(SLOT);
        assertThat(appB.listSessionIds(null)).isEmpty();

        appB.save(null, SLOT, STATE_KEY, new TestState("session-b"));

        assertThat(appA.get(null, SLOT, STATE_KEY, TestState.class))
                .contains(new TestState("session-a"));
        assertThat(appB.get(null, SLOT, STATE_KEY, TestState.class))
                .contains(new TestState("session-b"));
        assertThat(delegate.savedSessionIds())
                .containsExactlyInAnyOrder("room/app-a/" + SLOT, "room/app-b/" + SLOT);
    }

    @Test
    void scopesEveryDelegatedOperationAndCloseKeepsTheSharedStoreOpen() {
        InMemoryStateStore delegate = new InMemoryStateStore();
        RoomScopedAgentStateStore store = new RoomScopedAgentStateStore(delegate, "room-1");

        store.save("u-1", "s-1", "k-1", new TestState("v-1"));
        List<TestState> batch = List.of(new TestState("v-2"), new TestState("v-3"));
        store.save("u-1", "s-2", "k-1", batch);

        assertThat(delegate.exists("u-1", "room/room-1/s-1")).isTrue();
        assertThat(store.exists("u-1", "s-1")).isTrue();
        assertThat(store.getList("u-1", "s-2", "k-1", TestState.class)).containsExactlyElementsOf(batch);
        assertThat(store.listSessionIds("u-1")).containsExactlyInAnyOrder("s-1", "s-2");

        store.delete("u-1", "s-1", "k-1");
        assertThat(store.get("u-1", "s-1", "k-1", TestState.class)).isEmpty();
        store.delete("u-1", "s-2");
        assertThat(store.exists("u-1", "s-2")).isFalse();

        store.close();
        assertThat(delegate.closed).isFalse();
    }

    @Test
    void clearRoomRemovesOnlyThatRoomsSandboxSlots() {
        InMemoryStateStore delegate = new InMemoryStateStore();
        new RoomScopedAgentStateStore(delegate, "app-a").save(null, SLOT, STATE_KEY, new TestState("a"));
        new RoomScopedAgentStateStore(delegate, "app-b").save(null, SLOT, STATE_KEY, new TestState("b"));
        delegate.save(null, "plain-session", STATE_KEY, new TestState("plain"));

        int removed = RoomScopedAgentStateStore.clearRoom(delegate, "app-a");

        assertThat(removed).isEqualTo(1);
        assertThat(new RoomScopedAgentStateStore(delegate, "app-a").listSessionIds(null)).isEmpty();
        assertThat(new RoomScopedAgentStateStore(delegate, "app-b").listSessionIds(null)).containsExactly(SLOT);
        assertThat(delegate.savedSessionIds()).contains("plain-session", "room/app-b/" + SLOT);
    }

    @Test
    void rejectsBlankRoomAndSessionIds() {
        InMemoryStateStore delegate = new InMemoryStateStore();

        assertThatThrownBy(() -> new RoomScopedAgentStateStore(delegate, " "))
                .isInstanceOf(IllegalArgumentException.class);
        RoomScopedAgentStateStore store = new RoomScopedAgentStateStore(delegate, "app-a");
        assertThatThrownBy(() -> store.get(null, " ", STATE_KEY, TestState.class))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private record TestState(String value) implements State {
    }

    private static final class InMemoryStateStore implements AgentStateStore {

        private final Map<String, State> states = new HashMap<>();
        private final Map<String, List<? extends State>> lists = new HashMap<>();
        private final Set<String> sessions = new LinkedHashSet<>();
        private boolean closed;

        private static String user(String userId) {
            return userId == null || userId.isBlank() ? "__anon__" : userId;
        }

        private String key(String userId, String sessionId, String stateKey) {
            return user(userId) + "|" + sessionId + "|" + stateKey;
        }

        private String sessionKey(String userId, String sessionId) {
            return user(userId) + "|" + sessionId;
        }

        Set<String> savedSessionIds() {
            Set<String> ids = new LinkedHashSet<>();
            for (String sessionKey : sessions) {
                ids.add(sessionKey.substring(sessionKey.indexOf('|') + 1));
            }
            return ids;
        }

        @Override
        public void save(String userId, String sessionId, String stateKey, State state) {
            sessions.add(sessionKey(userId, sessionId));
            states.put(key(userId, sessionId, stateKey), state);
        }

        @Override
        public void save(String userId, String sessionId, String stateKey, List<? extends State> states) {
            sessions.add(sessionKey(userId, sessionId));
            lists.put(key(userId, sessionId, stateKey), new ArrayList<>(states));
        }

        @Override
        public <T extends State> Optional<T> get(String userId, String sessionId, String stateKey, Class<T> type) {
            State state = states.get(key(userId, sessionId, stateKey));
            return type.isInstance(state) ? Optional.of(type.cast(state)) : Optional.empty();
        }

        @Override
        public <T extends State> List<T> getList(String userId, String sessionId, String stateKey, Class<T> type) {
            List<? extends State> list = lists.get(key(userId, sessionId, stateKey));
            if (list == null) {
                return List.of();
            }
            return list.stream().filter(type::isInstance).map(type::cast).toList();
        }

        @Override
        public boolean exists(String userId, String sessionId) {
            return sessions.contains(sessionKey(userId, sessionId));
        }

        @Override
        public void delete(String userId, String sessionId) {
            sessions.remove(sessionKey(userId, sessionId));
            String prefix = sessionKey(userId, sessionId) + "|";
            states.keySet().removeIf(key -> key.startsWith(prefix));
            lists.keySet().removeIf(key -> key.startsWith(prefix));
        }

        @Override
        public void delete(String userId, String sessionId, String stateKey) {
            states.remove(key(userId, sessionId, stateKey));
            lists.remove(key(userId, sessionId, stateKey));
        }

        @Override
        public Set<String> listSessionIds(String userId) {
            Set<String> ids = new LinkedHashSet<>();
            String prefix = user(userId) + "|";
            for (String sessionKey : sessions) {
                if (sessionKey.startsWith(prefix)) {
                    ids.add(sessionKey.substring(prefix.length()));
                }
            }
            return ids;
        }

        @Override
        public void close() {
            closed = true;
        }
    }
}
