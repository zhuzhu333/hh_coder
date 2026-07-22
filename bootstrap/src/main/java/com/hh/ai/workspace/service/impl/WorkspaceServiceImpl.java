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

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hh.ai.config.WorkspaceProperties;
import com.hh.ai.framework.context.UserContext;
import com.hh.ai.framework.exception.ClientException;
import com.hh.ai.workspace.controller.request.FileNoteRequest;
import com.hh.ai.workspace.controller.vo.WorkspaceFileVO;
import com.hh.ai.workspace.service.WorkspaceService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.Resource;
import org.springframework.core.io.UrlResource;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.io.IOException;
import java.net.MalformedURLException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Slf4j
@Service
@RequiredArgsConstructor
public class WorkspaceServiceImpl implements WorkspaceService {

    private static final String NOTES_FILE = ".notes.json";

    private final WorkspaceProperties properties;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Override
    public List<WorkspaceFileVO> listFiles(String chatRoomId) {
        Path room = resolveInsideRoom(chatRoomId, "");
        try {
            Files.createDirectories(room);
            Map<String, String> notes = readNotes(room);
            try (var stream = Files.list(room)) {
                return stream
                        .filter(path -> !NOTES_FILE.equals(path.getFileName().toString()))
                        .sorted(fileComparator())
                        .map(path -> toVO(room, path, notes))
                        .toList();
            }
        } catch (IOException ex) {
            throw new ClientException("Failed to list workspace files");
        }
    }

    @Override
    public String readTextFile(String chatRoomId, String relativePath) {
        Path file = resolveInsideRoom(chatRoomId, relativePath);
        if (!Files.isRegularFile(file)) {
            throw new ClientException("Workspace file does not exist");
        }
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new ClientException("Failed to read workspace file");
        }
    }

    @Override
    public Resource download(String chatRoomId, String relativePath) {
        Path file = resolveInsideRoom(chatRoomId, relativePath);
        if (!Files.isRegularFile(file)) {
            throw new ClientException("Workspace file does not exist");
        }
        try {
            return new UrlResource(file.toUri());
        } catch (MalformedURLException ex) {
            throw new ClientException("Failed to download workspace file");
        }
    }

    @Override
    public void saveNote(String chatRoomId, FileNoteRequest request) {
        if (request == null || !StringUtils.hasText(request.getPath())) {
            throw new ClientException("Workspace file path cannot be empty");
        }
        Path file = resolveInsideRoom(chatRoomId, request.getPath());
        if (!Files.exists(file)) {
            throw new ClientException("Workspace file does not exist");
        }
        Path room = resolveInsideRoom(chatRoomId, "");
        Map<String, String> notes = new HashMap<>(readNotes(room));
        notes.put(request.getPath(), request.getNote() == null ? "" : request.getNote());
        try {
            Files.createDirectories(room);
            Files.writeString(room.resolve(NOTES_FILE), objectMapper.writeValueAsString(notes), StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new ClientException("Failed to save workspace note");
        }
    }

    private WorkspaceFileVO toVO(Path room, Path path, Map<String, String> notes) {
        String relativePath = room.relativize(path).toString().replace('\\', '/');
        boolean directory = Files.isDirectory(path);
        return WorkspaceFileVO.builder()
                .name(path.getFileName().toString())
                .path(relativePath)
                .directory(directory)
                .size(size(path, directory))
                .note(notes.get(relativePath))
                .children(directory ? children(room, path, notes) : List.of())
                .build();
    }

    private List<WorkspaceFileVO> children(Path room, Path directory, Map<String, String> notes) {
        try (var stream = Files.list(directory)) {
            return stream
                    .filter(path -> !NOTES_FILE.equals(path.getFileName().toString()))
                    .sorted(fileComparator())
                    .map(path -> toVO(room, path, notes))
                    .toList();
        } catch (IOException ex) {
            log.warn("Failed to list workspace child directory: {}", directory, ex);
            return List.of();
        }
    }

    private long size(Path path, boolean directory) {
        if (directory) {
            return 0L;
        }
        try {
            return Files.size(path);
        } catch (IOException ex) {
            return 0L;
        }
    }

    private Comparator<Path> fileComparator() {
        return Comparator.<Path, Boolean>comparing(Files::isRegularFile)
                .thenComparing(path -> path.getFileName().toString(), String.CASE_INSENSITIVE_ORDER);
    }

    private Map<String, String> readNotes(Path room) {
        Path notes = room.resolve(NOTES_FILE);
        if (!Files.isRegularFile(notes)) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(Files.readString(notes, StandardCharsets.UTF_8), new TypeReference<>() {});
        } catch (IOException ex) {
            return Map.of();
        }
    }

    private Path resolveInsideRoom(String chatRoomId, String relativePath) {
        String userId = UserContext.requireUser().getUserId();
        Path room = properties.roomPath(userId, chatRoomId);
        Path resolved = room.resolve(relativePath == null ? "" : relativePath).normalize();
        if (!resolved.startsWith(room)) {
            throw new ClientException("Invalid workspace path");
        }
        return resolved;
    }
}
