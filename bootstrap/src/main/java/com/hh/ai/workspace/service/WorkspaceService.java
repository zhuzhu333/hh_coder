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
package com.hh.ai.workspace.service;

import com.hh.ai.workspace.controller.request.FileNoteRequest;
import com.hh.ai.workspace.controller.vo.WorkspaceFileVO;
import org.springframework.core.io.Resource;

import java.util.List;

public interface WorkspaceService {

    List<WorkspaceFileVO> listFiles(String chatRoomId);

    String readTextFile(String chatRoomId, String relativePath);

    Resource download(String chatRoomId, String relativePath);

    void saveNote(String chatRoomId, FileNoteRequest request);

    // ------------------------------------------------------------------
    // App Studio scoped access: only the application root ({room}/output) is visible.
    // The caller (AppFileController) has already verified ownership of the APP room.
    // Internal directories (node_modules/.vite/dist/.git/coverage) are hidden; notes are
    // stored outside the application root so they never enter source snapshots.
    // ------------------------------------------------------------------

    List<WorkspaceFileVO> listAppFiles(String userId, String roomId);

    String readAppTextFile(String userId, String roomId, String relativePath);

    Resource downloadAppFile(String userId, String roomId, String relativePath);

    void saveAppNote(String userId, String roomId, String relativePath, String note);
}
