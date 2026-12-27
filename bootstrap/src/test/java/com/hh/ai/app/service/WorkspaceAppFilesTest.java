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
package com.hh.ai.app.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.hh.ai.config.WorkspaceProperties;
import com.hh.ai.framework.exception.ClientException;
import com.hh.ai.workspace.controller.vo.WorkspaceFileVO;
import com.hh.ai.workspace.service.impl.WorkspaceServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.core.io.Resource;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Application-root scoped workspace access: only {@code {workspace}/{userId}/{roomId}/output}
 * is visible; internal directories are hidden; traversal/absolute/Windows-drive paths are
 * rejected; notes are persisted outside the application root and never enter the tree or
 * source snapshots.
 */
class WorkspaceAppFilesTest {

    private static final String USER_ID = "user-1";
    private static final String ROOM_ID = "room-1";
    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir
    Path tempDir;

    private WorkspaceServiceImpl service;
    private Path room;
    private Path output;

    @BeforeEach
    void setUp() throws IOException {
        service = new WorkspaceServiceImpl(new WorkspaceProperties(tempDir.toString()));
        room = tempDir.toAbsolutePath().normalize().resolve(USER_ID).resolve(ROOM_ID);
        output = room.resolve("output");
        Files.createDirectories(output);

        write("index.html", "<!doctype html><html><body><div id=\"root\"></div></body></html>");
        write("package.json", "{\"name\":\"starter\"}");
        write("src/App.tsx", "export default function App() { return <h1>Hello</h1>; }");
        write("src/main.tsx", "import App from './App';");
        write("src/components/Header.tsx", "export function Header() { return <header />; }");

        // internal / ignored directories that must never leak into the file tree
        write("node_modules/react/index.js", "module.exports = {};");
        write("node_modules/.package-lock.json", "{}");
        write("dist/assets/app.js", "console.log('built');");
        write(".vite/deps/react.js", "export default {};");
        write(".git/config", "[core]");
        write("coverage/index.html", "coverage");
        write(".turbo/cache.txt", "cache");
        write(".next/build.txt", "next");

        // files outside the application root must never be listed or readable
        writeAt(room.resolve("artifacts/screenshot-desktop-1.png"), "png-bytes");
        writeAt(room.resolve("outside.txt"), "room-level secret");
    }

    // ------------------------------------------------------------------
    // listAppFiles
    // ------------------------------------------------------------------

    @Test
    void listAppFilesReturnsOnlyTheOutputTreeAndRecursesIntoSourceDirectories() {
        // an (unexpected) notes file inside output must be hidden from the tree as well
        try {
            write(".app-notes.json", "{\"ignored\":\"inside-output\"}");
            write(".notes.json", "{\"legacy\":\"ignored\"}");
            // notes live at room level, outside output, and are joined onto tree nodes by path
            writeAt(room.resolve(".app-notes.json"), "{\"index.html\":\"首页说明\"}");
        } catch (IOException ex) {
            throw new IllegalStateException(ex);
        }
        List<WorkspaceFileVO> tree = service.listAppFiles(USER_ID, ROOM_ID);

        assertThat(tree).extracting(WorkspaceFileVO::getName)
                .as("directories first, then files; hidden/internal entries and room-level files excluded")
                .containsExactly("src", "index.html", "package.json");
        assertThat(tree).extracting(WorkspaceFileVO::getPath)
                .containsExactly("src", "index.html", "package.json");
        assertThat(tree).noneMatch(node -> node.getName().equals(".app-notes.json")
                || node.getName().equals(".notes.json")
                || node.getName().equals("node_modules")
                || node.getName().equals("dist")
                || node.getName().equals(".vite")
                || node.getName().equals(".git")
                || node.getName().equals("coverage")
                || node.getName().equals("artifacts")
                || node.getName().equals("outside.txt"));

        WorkspaceFileVO src = tree.get(0);
        assertThat(src.isDirectory()).isTrue();
        assertThat(src.getSize()).isZero();
        assertThat(src.getChildren()).extracting(WorkspaceFileVO::getName)
                .containsExactly("components", "App.tsx", "main.tsx");
        assertThat(src.getChildren()).extracting(WorkspaceFileVO::getPath)
                .containsExactly("src/components", "src/App.tsx", "src/main.tsx");
        assertThat(tree.get(1).getName()).isEqualTo("index.html");
        assertThat(tree.get(1).getNote()).as("room-level notes join onto the output tree").isEqualTo("首页说明");
        assertThat(src.getNote()).isNull();

        WorkspaceFileVO components = src.getChildren().get(0);
        assertThat(components.isDirectory()).isTrue();
        assertThat(components.getChildren()).singleElement().satisfies(header -> {
            assertThat(header.getName()).isEqualTo("Header.tsx");
            assertThat(header.getPath()).isEqualTo("src/components/Header.tsx");
            assertThat(header.isDirectory()).isFalse();
            assertThat(header.getSize()).isPositive();
            assertThat(header.getChildren()).isEmpty();
        });

        WorkspaceFileVO app = src.getChildren().get(1);
        assertThat(app.isDirectory()).isFalse();
        assertThat(app.getSize()).isEqualTo("export default function App() { return <h1>Hello</h1>; }".length());
        assertThat(app.getChildren()).isEmpty();

        // nothing under node_modules/dist/.git/... was traversed anywhere in the tree
        List<String> allPaths = flattenPaths(tree);
        assertThat(allPaths)
                .doesNotContain("node_modules", "dist", ".vite", ".git", "coverage", ".turbo", ".next")
                .noneMatch(path -> path.contains("node_modules") || path.contains("dist/")
                        || path.contains(".git") || path.contains("coverage"));
        assertThat(allPaths).containsExactly(
                "src", "src/components", "src/components/Header.tsx",
                "src/App.tsx", "src/main.tsx", "index.html", "package.json");
    }

    @Test
    void listAppFilesCreatesTheApplicationRootWhenMissingAndReturnsEmptyTree() {
        List<WorkspaceFileVO> tree = service.listAppFiles("fresh-user", "fresh-room");

        assertThat(tree).isEmpty();
        assertThat(tempDir.resolve("fresh-user").resolve("fresh-room").resolve("output")).isDirectory();
    }

    @Test
    void listAppFilesToleratesMalformedNotesFile() throws IOException {
        Files.writeString(room.resolve(".app-notes.json"), "{not-valid-json", StandardCharsets.UTF_8);

        List<WorkspaceFileVO> tree = service.listAppFiles(USER_ID, ROOM_ID);

        assertThat(tree).extracting(WorkspaceFileVO::getName).containsExactly("src", "index.html", "package.json");
        assertThat(tree).allSatisfy(node -> assertThat(node.getNote()).isNull());
    }

    // ------------------------------------------------------------------
    // readAppTextFile
    // ------------------------------------------------------------------

    @Test
    void readAppTextFileReadsFilesInsideTheApplicationRoot() {
        assertThat(service.readAppTextFile(USER_ID, ROOM_ID, "src/App.tsx"))
                .isEqualTo("export default function App() { return <h1>Hello</h1>; }");
        assertThat(service.readAppTextFile(USER_ID, ROOM_ID, "index.html")).startsWith("<!doctype html>");
        assertThat(service.readAppTextFile(USER_ID, ROOM_ID, " src/App.tsx "))
                .as("path is trimmed before resolution")
                .isEqualTo("export default function App() { return <h1>Hello</h1>; }");
    }

    @Test
    void readAppTextFileRejectsMissingFilesDirectoriesAndNullPath() {
        assertThatThrownBy(() -> service.readAppTextFile(USER_ID, ROOM_ID, "src/Missing.tsx"))
                .isInstanceOf(ClientException.class)
                .hasMessage("Application file does not exist");
        assertThatThrownBy(() -> service.readAppTextFile(USER_ID, ROOM_ID, "src"))
                .isInstanceOf(ClientException.class)
                .hasMessage("Application file does not exist");
        assertThatThrownBy(() -> service.readAppTextFile(USER_ID, ROOM_ID, null))
                .isInstanceOf(ClientException.class)
                .hasMessage("Application file does not exist");
        assertThatThrownBy(() -> service.readAppTextFile(USER_ID, ROOM_ID, "   "))
                .isInstanceOf(ClientException.class)
                .hasMessage("Application file does not exist");
    }

    @Test
    void readAppTextFileRejectsTraversalAndAbsoluteAndWindowsDrivePaths() {
        List<String> unsafePaths = List.of(
                "../outside.txt",
                "..\\outside.txt",
                "src/../../outside.txt",
                "src/../../../user-2/room-2/output/secret.txt",
                "../../user-2/room-2/output/secret.txt",
                "/etc/passwd",
                "\\Windows\\win.ini",
                "C:\\Windows\\win.ini",
                "C:/Windows/win.ini",
                "c:\\orca\\hh_coder\\workspace\\user-1\\room-1\\output\\secret.txt");
        for (String path : unsafePaths) {
            assertThatThrownBy(() -> service.readAppTextFile(USER_ID, ROOM_ID, path))
                    .as("path=%s", path)
                    .isInstanceOf(ClientException.class)
                    .hasMessage("Invalid application file path");
        }
        // traversal attempt that would land in the room root (artifacts/outside) is rejected too
        assertThatThrownBy(() -> service.readAppTextFile(USER_ID, ROOM_ID, "../artifacts/screenshot-desktop-1.png"))
                .isInstanceOf(ClientException.class)
                .hasMessage("Invalid application file path");
    }

    @Test
    void readAppTextFileRejectsPathsInsideIgnoredInternalDirectories() {
        List<String> ignoredPaths = List.of(
                "node_modules/react/index.js",
                "node_modules/.package-lock.json",
                "dist/assets/app.js",
                ".vite/deps/react.js",
                ".git/config",
                "coverage/index.html",
                ".turbo/cache.txt",
                ".next/build.txt",
                "src/node_modules/evil.js");
        for (String path : ignoredPaths) {
            assertThatThrownBy(() -> service.readAppTextFile(USER_ID, ROOM_ID, path))
                    .as("path=%s", path)
                    .isInstanceOf(ClientException.class)
                    .hasMessage("Application file is not accessible");
        }
    }

    @Test
    void readAppTextFileRejectsFilesLargerThanThePreviewLimit() throws IOException {
        write("big.txt", "x".repeat(2 * 1024 * 1024 + 10));

        assertThatThrownBy(() -> service.readAppTextFile(USER_ID, ROOM_ID, "big.txt"))
                .isInstanceOf(ClientException.class)
                .hasMessage("Application file is too large to preview");
    }

    // ------------------------------------------------------------------
    // downloadAppFile
    // ------------------------------------------------------------------

    @Test
    void downloadAppFileStreamsTheFileContent() throws IOException {
        Resource resource = service.downloadAppFile(USER_ID, ROOM_ID, "src/App.tsx");
        assertThat(resource.exists()).isTrue();
        assertThat(resource.getFilename()).isEqualTo("App.tsx");
        try (InputStream input = resource.getInputStream()) {
            assertThat(new String(input.readAllBytes(), StandardCharsets.UTF_8))
                    .isEqualTo("export default function App() { return <h1>Hello</h1>; }");
        }

        Resource binary = service.downloadAppFile(USER_ID, ROOM_ID, "src/components/Header.tsx");
        assertThat(binary.exists()).isTrue();
        assertThat(binary.getFilename()).isEqualTo("Header.tsx");
    }

    @Test
    void downloadAppFileRejectsMissingTraversalAndIgnoredPaths() {
        assertThatThrownBy(() -> service.downloadAppFile(USER_ID, ROOM_ID, "src/Missing.tsx"))
                .isInstanceOf(ClientException.class)
                .hasMessage("Application file does not exist");
        assertThatThrownBy(() -> service.downloadAppFile(USER_ID, ROOM_ID, "src"))
                .isInstanceOf(ClientException.class)
                .hasMessage("Application file does not exist");
        assertThatThrownBy(() -> service.downloadAppFile(USER_ID, ROOM_ID, "../outside.txt"))
                .isInstanceOf(ClientException.class)
                .hasMessage("Invalid application file path");
        assertThatThrownBy(() -> service.downloadAppFile(USER_ID, ROOM_ID, "C:\\Windows\\win.ini"))
                .isInstanceOf(ClientException.class)
                .hasMessage("Invalid application file path");
        assertThatThrownBy(() -> service.downloadAppFile(USER_ID, ROOM_ID, "node_modules/react/index.js"))
                .isInstanceOf(ClientException.class)
                .hasMessage("Application file is not accessible");
        assertThatThrownBy(() -> service.downloadAppFile(USER_ID, ROOM_ID, "dist/assets/app.js"))
                .isInstanceOf(ClientException.class)
                .hasMessage("Application file is not accessible");
    }

    // ------------------------------------------------------------------
    // saveAppNote
    // ------------------------------------------------------------------

    @Test
    void saveAppNoteWritesOutsideTheApplicationRootAndSurfacesInTheFileTree() throws IOException {
        service.saveAppNote(USER_ID, ROOM_ID, "src/App.tsx", "应用入口组件");

        Path notesFile = room.resolve(".app-notes.json");
        assertThat(notesFile).isRegularFile();
        assertThat(output.resolve(".app-notes.json")).as("notes must never be written inside output")
                .doesNotExist();
        assertThat(output.resolve(".notes.json")).doesNotExist();
        Map<String, String> notes = JSON.readValue(Files.readString(notesFile, StandardCharsets.UTF_8),
                new TypeReference<>() {
                });
        assertThat(notes).containsExactly(Map.entry("src/App.tsx", "应用入口组件"));

        List<WorkspaceFileVO> tree = service.listAppFiles(USER_ID, ROOM_ID);
        assertThat(tree).extracting(WorkspaceFileVO::getName)
                .as("the notes file itself is not part of the file tree")
                .containsExactly("src", "index.html", "package.json");
        WorkspaceFileVO src = tree.get(0);
        assertThat(src.getChildren()).filteredOn(node -> node.getName().equals("App.tsx"))
                .singleElement()
                .satisfies(node -> assertThat(node.getNote()).isEqualTo("应用入口组件"));
        assertThat(tree.get(1).getNote()).isNull();

        // a second note keeps the first one; updating a path replaces only that note
        service.saveAppNote(USER_ID, ROOM_ID, "index.html", "页面壳");
        service.saveAppNote(USER_ID, ROOM_ID, "src/App.tsx", "更新后的说明");
        Map<String, String> updated = JSON.readValue(Files.readString(notesFile, StandardCharsets.UTF_8),
                new TypeReference<>() {
                });
        assertThat(updated).containsExactlyInAnyOrderEntriesOf(Map.of(
                "src/App.tsx", "更新后的说明",
                "index.html", "页面壳"));
        List<WorkspaceFileVO> reloaded = service.listAppFiles(USER_ID, ROOM_ID);
        assertThat(reloaded.get(1).getName()).isEqualTo("index.html");
        assertThat(reloaded.get(1).getNote()).isEqualTo("页面壳");
        assertThat(reloaded.get(0).getChildren()).filteredOn(node -> node.getName().equals("App.tsx"))
                .singleElement()
                .satisfies(node -> assertThat(node.getNote()).isEqualTo("更新后的说明"));
    }

    @Test
    void saveAppNoteNullNoteIsStoredAsEmptyString() throws IOException {
        service.saveAppNote(USER_ID, ROOM_ID, "src/main.tsx", null);

        Map<String, String> notes = JSON.readValue(
                Files.readString(room.resolve(".app-notes.json"), StandardCharsets.UTF_8),
                new TypeReference<>() {
                });
        assertThat(notes).containsEntry("src/main.tsx", "");
        assertThat(output.resolve(".app-notes.json")).doesNotExist();
    }

    @Test
    void saveAppNoteRejectsBlankMissingTraversalAndIgnoredPaths() {
        assertThatThrownBy(() -> service.saveAppNote(USER_ID, ROOM_ID, "  ", "note"))
                .isInstanceOf(ClientException.class)
                .hasMessage("Application file path cannot be empty");
        assertThatThrownBy(() -> service.saveAppNote(USER_ID, ROOM_ID, null, "note"))
                .isInstanceOf(ClientException.class)
                .hasMessage("Application file path cannot be empty");
        assertThatThrownBy(() -> service.saveAppNote(USER_ID, ROOM_ID, "src/Missing.tsx", "note"))
                .isInstanceOf(ClientException.class)
                .hasMessage("Application file does not exist");
        assertThatThrownBy(() -> service.saveAppNote(USER_ID, ROOM_ID, "../outside.txt", "note"))
                .isInstanceOf(ClientException.class)
                .hasMessage("Invalid application file path");
        assertThatThrownBy(() -> service.saveAppNote(USER_ID, ROOM_ID, "C:\\Windows\\win.ini", "note"))
                .isInstanceOf(ClientException.class)
                .hasMessage("Invalid application file path");
        assertThatThrownBy(() -> service.saveAppNote(USER_ID, ROOM_ID, "node_modules/react/index.js", "note"))
                .isInstanceOf(ClientException.class)
                .hasMessage("Application file is not accessible");
        // only the pre-existing room-level fixture notes file exists; nothing was written into output
        assertThat(output.resolve(".app-notes.json")).doesNotExist();
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private void write(String relativeToOutput, String content) throws IOException {
        writeAt(output.resolve(relativeToOutput), content);
    }

    private static void writeAt(Path file, String content) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private static List<String> flattenPaths(List<WorkspaceFileVO> nodes) {
        List<String> paths = new ArrayList<>();
        for (WorkspaceFileVO node : nodes) {
            paths.add(node.getPath());
            if (node.getChildren() != null && !node.getChildren().isEmpty()) {
                paths.addAll(flattenPaths(node.getChildren()));
            }
        }
        return paths;
    }
}
