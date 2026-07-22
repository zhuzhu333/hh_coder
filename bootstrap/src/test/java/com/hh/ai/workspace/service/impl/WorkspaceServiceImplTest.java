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
package com.hh.ai.workspace.service.impl;

import com.hh.ai.config.WorkspaceProperties;
import com.hh.ai.framework.context.LoginUser;
import com.hh.ai.framework.context.UserContext;
import com.hh.ai.framework.exception.ClientException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class WorkspaceServiceImplTest {

    @TempDir
    Path tempDir;

    @AfterEach
    void tearDown() {
        UserContext.clear();
    }

    @Test
    void listFilesReturnsCurrentUserRoomFiles() throws Exception {
        UserContext.set(LoginUser.builder().userId("user-1").username("alice").role("user").build());
        Path roomPath = tempDir.resolve("user-1").resolve("room-1");
        Files.createDirectories(roomPath);
        Files.writeString(roomPath.resolve("plan.md"), "# Tokyo");
        WorkspaceServiceImpl service = new WorkspaceServiceImpl(new WorkspaceProperties(tempDir.toString()));

        assertThat(service.listFiles("room-1"))
                .singleElement()
                .satisfies(file -> {
                    assertThat(file.getName()).isEqualTo("plan.md");
                    assertThat(file.getPath()).isEqualTo("plan.md");
                    assertThat(file.isDirectory()).isFalse();
                });
    }

    @Test
    void readTextFileRejectsPathTraversal() {
        UserContext.set(LoginUser.builder().userId("user-1").username("alice").role("user").build());
        WorkspaceServiceImpl service = new WorkspaceServiceImpl(new WorkspaceProperties(tempDir.toString()));

        assertThatThrownBy(() -> service.readTextFile("room-1", "../secret.txt"))
                .isInstanceOf(ClientException.class)
                .hasMessageContaining("Invalid workspace path");
    }
}
