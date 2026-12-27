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
import java.util.Set;

@Slf4j
@Service
@RequiredArgsConstructor
public class WorkspaceServiceImpl implements WorkspaceService {

    private static final String NOTES_FILE = ".notes.json";

    private static final String APP_NOTES_FILE = ".app-notes.json";

    private static final Set<String> APP_IGNORED_DIRECTORIES = Set.of(
            "node_modules", ".vite", "dist", ".git", "coverage", ".turbo", ".next", ".hh-screenshots");

    private static final int APP_FILE_TEXT_PREVIEW_LIMIT = 2 * 1024 * 1024;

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

    // ------------------------------------------------------------------
    // App Studio scoped access (application root only)
    // ------------------------------------------------------------------

    @Override
    public List<WorkspaceFileVO> listAppFiles(String userId, String roomId) {
        Path appRoot = appRoot(userId, roomId);
        try {
            Files.createDirectories(appRoot);
            Map<String, String> notes = readAppNotes(roomPath(userId, roomId));
            return listAppChildren(appRoot, appRoot, notes);
        } catch (IOException ex) {
            throw new ClientException("Failed to list application files");
        }
    }

    @Override
    public String readAppTextFile(String userId, String roomId, String relativePath) {
        Path file = resolveInsideAppRoot(userId, roomId, relativePath);
        if (!Files.isRegularFile(file)) {
            throw new ClientException("Application file does not exist");
        }
        try {
            if (Files.size(file) > APP_FILE_TEXT_PREVIEW_LIMIT) {
                throw new ClientException("Application file is too large to preview");
            }
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new ClientException("Failed to read application file");
        }
    }

    @Override
    public Resource downloadAppFile(String userId, String roomId, String relativePath) {
        Path file = resolveInsideAppRoot(userId, roomId, relativePath);
        if (!Files.isRegularFile(file)) {
            throw new ClientException("Application file does not exist");
        }
        try {
            return new UrlResource(file.toUri());
        } catch (MalformedURLException ex) {
            throw new ClientException("Failed to download application file");
        }
    }

    @Override
    public void saveAppNote(String userId, String roomId, String relativePath, String note) {
        if (!StringUtils.hasText(relativePath)) {
            throw new ClientException("Application file path cannot be empty");
        }
        Path file = resolveInsideAppRoot(userId, roomId, relativePath);
        if (!Files.exists(file)) {
            throw new ClientException("Application file does not exist");
        }
        Path room = roomPath(userId, roomId);
        Map<String, String> notes = new HashMap<>(readAppNotes(room));
        String normalizedPath = appRoot(userId, roomId).relativize(file).toString().replace('\\', '/');
        notes.put(normalizedPath, note == null ? "" : note);
        try {
            Files.createDirectories(room);
            Files.writeString(room.resolve(APP_NOTES_FILE), objectMapper.writeValueAsString(notes),
                    StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new ClientException("Failed to save application note");
        }
    }

    private List<WorkspaceFileVO> listAppChildren(Path appRoot, Path directory, Map<String, String> notes) {
        try (var stream = Files.list(directory)) {
            return stream
                    .filter(path -> !NOTES_FILE.equals(path.getFileName().toString()))
                    .filter(path -> !(Files.isDirectory(path)
                            && APP_IGNORED_DIRECTORIES.contains(path.getFileName().toString())))
                    .filter(path -> !APP_NOTES_FILE.equals(path.getFileName().toString()))
                    .filter(path -> !path.getFileName().toString().equals("_restore_stage"))
                    .sorted(fileComparator())
                    .map(path -> toAppVO(appRoot, path, notes))
                    .toList();
        } catch (IOException ex) {
            log.warn("Failed to list application directory: {}", directory, ex);
            return List.of();
        }
    }

    private WorkspaceFileVO toAppVO(Path appRoot, Path path, Map<String, String> notes) {
        String relativePath = appRoot.relativize(path).toString().replace('\\', '/');
        boolean directory = Files.isDirectory(path);
        return WorkspaceFileVO.builder()
                .name(path.getFileName().toString())
                .path(relativePath)
                .directory(directory)
                .size(size(path, directory))
                .note(notes.get(relativePath))
                .children(directory ? listAppChildren(appRoot, path, notes) : List.of())
                .build();
    }

    private Map<String, String> readAppNotes(Path room) {
        Path notes = room.resolve(APP_NOTES_FILE);
        if (!Files.isRegularFile(notes)) {
            return Map.of();
        }
        try {
            return objectMapper.readValue(Files.readString(notes, StandardCharsets.UTF_8), new TypeReference<>() {});
        } catch (IOException ex) {
            return Map.of();
        }
    }

    private Path roomPath(String userId, String roomId) {
        if (!StringUtils.hasText(userId) || !StringUtils.hasText(roomId)) {
            throw new ClientException("Invalid application workspace");
        }
        return properties.roomPath(userId, roomId).normalize();
    }

    private Path appRoot(String userId, String roomId) {
        Path base = properties.basePath();
        Path root = roomPath(userId, roomId).resolve("output").normalize();
        if (!root.startsWith(base)) {
            throw new ClientException("Invalid application workspace");
        }
        return root;
    }

    private Path resolveInsideAppRoot(String userId, String roomId, String relativePath) {
        Path root = appRoot(userId, roomId);
        String raw = relativePath == null ? "" : relativePath.trim();
        if (raw.startsWith("/") || raw.startsWith("\\") || raw.matches("^[A-Za-z]:.*")) {
            throw new ClientException("Invalid application file path");
        }
        Path resolved = root.resolve(raw).normalize();
        if (!resolved.startsWith(root)) {
            throw new ClientException("Invalid application file path");
        }
        Path relative = root.relativize(resolved);
        for (Path segment : relative) {
            if (APP_IGNORED_DIRECTORIES.contains(segment.toString())) {
                throw new ClientException("Application file is not accessible");
            }
        }
        return resolved;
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
