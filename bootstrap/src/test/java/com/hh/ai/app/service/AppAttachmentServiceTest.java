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

import com.hh.ai.app.controller.vo.AppAttachmentVO;
import com.hh.ai.app.dao.entity.AppAttachmentDO;
import com.hh.ai.app.dao.mapper.AppAttachmentMapper;
import com.hh.ai.app.model.AttachmentPayload;
import com.hh.ai.app.service.AppAttachmentService.AttachmentContent;
import com.hh.ai.app.service.AppAttachmentService.ImageType;
import com.hh.ai.chat.dao.entity.ChatRoomDO;
import com.hh.ai.config.WorkspaceProperties;
import com.hh.ai.framework.exception.ClientException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Image attachment storage and validation ({@link AppAttachmentService}): magic-byte format
 * sniffing, 5MB / 4-image limits, private storage under
 * {@code {workspace}/{userId}/{appId}/attachments} (never inside output), ownership-scoped
 * read/delete, run snapshot resolution and missing-file handling at execution time.
 */
class AppAttachmentServiceTest {

    private static final String USER_ID = "user-1";
    private static final String OTHER_USER_ID = "user-2";
    private static final String APP_ID = "app-1";

    @TempDir
    Path tempDir;

    private AppAttachmentMapper attachmentMapper;
    private AppConversationService conversationService;
    private AppAttachmentService service;
    private Path workspaceBase;
    private ChatRoomDO room;
    private Map<String, AppAttachmentDO> rows;

    @BeforeEach
    void setUp() {
        workspaceBase = tempDir.toAbsolutePath().normalize();
        rows = new ConcurrentHashMap<>();
        attachmentMapper = mock(AppAttachmentMapper.class);
        conversationService = mock(AppConversationService.class);
        service = new AppAttachmentService(attachmentMapper, new WorkspaceProperties(workspaceBase.toString()),
                conversationService);
        room = ChatRoomDO.builder()
                .id(APP_ID)
                .ownerId(USER_ID)
                .title("参考图应用")
                .roomType("APP")
                .currentConversationId(APP_ID + "-c1")
                .deleted(0)
                .build();
        when(conversationService.currentConversationId(room)).thenReturn(APP_ID + "-c1");
        when(attachmentMapper.insert(any(AppAttachmentDO.class))).thenAnswer(invocation -> {
            AppAttachmentDO row = invocation.getArgument(0);
            rows.put(row.getId(), copy(row));
            return 1;
        });
        when(attachmentMapper.selectById(anyString())).thenAnswer(invocation ->
                copy(rows.get(invocation.getArgument(0))));
        when(attachmentMapper.deleteById(anyString())).thenAnswer(invocation -> {
            AppAttachmentDO removed = rows.remove(invocation.getArgument(0));
            return removed == null ? 0 : 1;
        });
    }

    // ------------------------------------------------------------------
    // magic-byte format detection
    // ------------------------------------------------------------------

    @Test
    void imageTypeDetectsTheFourAcceptedFormatsFromMagicBytesOnly() {
        assertThat(ImageType.detect(pngBytes())).isEqualTo(ImageType.PNG);
        assertThat(ImageType.detect(jpegBytes())).isEqualTo(ImageType.JPEG);
        assertThat(ImageType.detect(gifBytes())).isEqualTo(ImageType.GIF);
        assertThat(ImageType.detect(webpBytes())).isEqualTo(ImageType.WEBP);

        assertThat(ImageType.PNG.mimeType()).isEqualTo("image/png");
        assertThat(ImageType.PNG.extension()).isEqualTo("png");
        assertThat(ImageType.JPEG.mimeType()).isEqualTo("image/jpeg");
        assertThat(ImageType.JPEG.extension()).isEqualTo("jpg");
        assertThat(ImageType.GIF.mimeType()).isEqualTo("image/gif");
        assertThat(ImageType.GIF.extension()).isEqualTo("gif");
        assertThat(ImageType.WEBP.mimeType()).isEqualTo("image/webp");
        assertThat(ImageType.WEBP.extension()).isEqualTo("webp");

        // anything else is rejected, even with an image extension / Content-Type
        assertThat(ImageType.detect(null)).isNull();
        assertThat(ImageType.detect(new byte[0])).isNull();
        assertThat(ImageType.detect(new byte[]{0x01, 0x02, 0x03, 0x04})).isNull();
        assertThat(ImageType.detect("<svg xmlns=\"http://www.w3.org/2000/svg\"/>".getBytes(StandardCharsets.UTF_8)))
                .isNull();
        assertThat(ImageType.detect("RIFF1234AVI ".getBytes(StandardCharsets.US_ASCII))).isNull();
        assertThat(ImageType.detect("GIF00a".getBytes(StandardCharsets.US_ASCII))).isNull();
    }

    // ------------------------------------------------------------------
    // upload
    // ------------------------------------------------------------------

    @Test
    void uploadStoresTheImageUnderTheAppAttachmentsDirAndReturnsItsDescriptor() throws IOException {
        byte[] content = pngBytes();

        AppAttachmentVO vo = service.upload(room, "C:\\Users\\me\\参考图.png", content);

        assertThat(vo.getId()).isNotBlank();
        assertThat(vo.getFileName()).isEqualTo("参考图.png");
        assertThat(vo.getMimeType()).isEqualTo("image/png");
        assertThat(vo.getSizeBytes()).isEqualTo(content.length);

        AppAttachmentDO row = rows.get(vo.getId());
        assertThat(row).isNotNull();
        assertThat(row.getRoomId()).isEqualTo(APP_ID);
        assertThat(row.getUserId()).isEqualTo(USER_ID);
        assertThat(row.getConversationId()).isEqualTo(APP_ID + "-c1");
        assertThat(row.getFileName()).isEqualTo("参考图.png");
        assertThat(row.getMimeType()).isEqualTo("image/png");
        assertThat(row.getSizeBytes()).isEqualTo((long) content.length);
        assertThat(row.getStorageName()).isEqualTo(vo.getId() + ".png");
        assertThat(row.getCreateTime()).isNotNull();

        Path expectedDir = workspaceBase.resolve(USER_ID).resolve(APP_ID).resolve("attachments");
        Path file = expectedDir.resolve(row.getStorageName());
        assertThat(file).exists().hasBinaryContent(content);
        assertThat(service.attachmentsDir(room)).isEqualTo(expectedDir);
        // attachments live outside output: nothing was created under output / snapshots
        assertThat(workspaceBase.resolve(USER_ID).resolve(APP_ID).resolve("output")).doesNotExist();
    }

    @Test
    void uploadTrustsMagicBytesNotTheClientFileNameOrContentType() {
        // a JPEG named evil.txt is accepted and stored with the real mime / .jpg extension
        AppAttachmentVO vo = service.upload(room, "evil.txt", jpegBytes());

        AppAttachmentDO row = rows.get(vo.getId());
        assertThat(row.getMimeType()).isEqualTo("image/jpeg");
        assertThat(row.getStorageName()).endsWith(".jpg");
        assertThat(row.getFileName()).as("display name keeps the client base name").isEqualTo("evil.txt");
    }

    @Test
    void uploadRejectsEmptyNonImageAndOversizedFilesWithA020008WithoutWritingAnything() {
        assertThatThrownBy(() -> service.upload(room, "empty.png", new byte[0]))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> {
                    assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020008");
                    assertThat(((ClientException) ex).getErrorMessage()).contains("不能为空");
                });
        assertThatThrownBy(() -> service.upload(room, "empty.png", null))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020008"));

        byte[] fakePng = "this is definitely not a png".getBytes(StandardCharsets.UTF_8);
        assertThatThrownBy(() -> service.upload(room, "fake.png", fakePng))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> {
                    assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020008");
                    assertThat(((ClientException) ex).getErrorMessage()).isEqualTo("仅支持 PNG、JPEG、WebP、GIF 格式的图片。");
                });

        byte[] oversized = pngBytesOfSize((int) AppAttachmentService.MAX_ATTACHMENT_BYTES + 1);
        assertThatThrownBy(() -> service.upload(room, "big.png", oversized))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> {
                    assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020008");
                    assertThat(((ClientException) ex).getErrorMessage()).isEqualTo("单张图片不能超过 5MB。");
                });

        assertThat(rows).isEmpty();
        verify(attachmentMapper, never()).insert(any(AppAttachmentDO.class));
        assertThat(workspaceBase.resolve(USER_ID).resolve(APP_ID).resolve("attachments")).doesNotExist();
    }

    @Test
    void uploadAcceptsAnImageAtExactlyTheFiveMegabyteLimit() {
        byte[] maxSize = pngBytesOfSize((int) AppAttachmentService.MAX_ATTACHMENT_BYTES);

        AppAttachmentVO vo = service.upload(room, "boundary.png", maxSize);

        assertThat(vo.getSizeBytes()).isEqualTo(AppAttachmentService.MAX_ATTACHMENT_BYTES);
        assertThat(rows).containsKey(vo.getId());
    }

    @Test
    void uploadRemovesTheStoredFileWhenTheRowInsertFails() {
        when(attachmentMapper.insert(any(AppAttachmentDO.class))).thenThrow(new RuntimeException("db down"));

        assertThatThrownBy(() -> service.upload(room, "参考图.png", pngBytes()))
                .isInstanceOf(RuntimeException.class)
                .hasMessage("db down");

        Path dir = workspaceBase.resolve(USER_ID).resolve(APP_ID).resolve("attachments");
        assertThat(dir).isDirectory();
        try (var files = Files.list(dir)) {
            assertThat(files.toList()).isEmpty();
        } catch (IOException ex) {
            throw new AssertionError(ex);
        }
    }

    @Test
    void sanitizeFileNameKeepsTheBaseNameStripsControlsAndBoundsLength() {
        assertThat(AppAttachmentService.sanitizeFileName("C:\\Users\\me\\参考图.png", "png")).isEqualTo("参考图.png");
        assertThat(AppAttachmentService.sanitizeFileName("/tmp/a/b.JPEG", "jpg")).isEqualTo("b.JPEG");
        assertThat(AppAttachmentService.sanitizeFileName(null, "png")).isEqualTo("image.png");
        assertThat(AppAttachmentService.sanitizeFileName("   ", "png")).isEqualTo("image.png");
        assertThat(AppAttachmentService.sanitizeFileName("..", "png")).isEqualTo("image.png");
        assertThat(AppAttachmentService.sanitizeFileName("bad\u0000name\n.png", "png")).isEqualTo("badname.png");

        String longName = "图".repeat(150) + ".png";
        String sanitized = AppAttachmentService.sanitizeFileName(longName, "png");
        assertThat(sanitized.codePointCount(0, sanitized.length())).isEqualTo(120);
        // every produced name is valid UTF-16 (no split surrogate pair)
        String emojiName = "😀".repeat(130);
        String sanitizedEmoji = AppAttachmentService.sanitizeFileName(emojiName, "png");
        assertThat(sanitizedEmoji.codePointCount(0, sanitizedEmoji.length())).isEqualTo(120);
        assertThat(sanitizedEmoji.length()).isEqualTo(240);
    }

    // ------------------------------------------------------------------
    // read
    // ------------------------------------------------------------------

    @Test
    void readReturnsTheStoredBytesAndRejectsMissingForeignAndFilelessAttachmentsWithA020018() throws IOException {
        AppAttachmentVO uploaded = service.upload(room, "参考图.png", pngBytes());

        AttachmentContent content = service.read(room, uploaded.getId());
        assertThat(content.id()).isEqualTo(uploaded.getId());
        assertThat(content.fileName()).isEqualTo("参考图.png");
        assertThat(content.mimeType()).isEqualTo("image/png");
        assertThat(content.bytes()).isEqualTo(pngBytes());

        // unknown id
        assertA020018(() -> service.read(room, "att-missing"));
        assertA020018(() -> service.read(room, "  "));
        assertA020018(() -> service.read(room, null));

        // row belonging to another app or another user never leaks
        rows.put("att-other-app", row("att-other-app", "app-2", USER_ID, "att-other-app.png"));
        rows.put("att-other-user", row("att-other-user", APP_ID, OTHER_USER_ID, "att-other-user.png"));
        assertA020018(() -> service.read(room, "att-other-app"));
        assertA020018(() -> service.read(room, "att-other-user"));

        // row exists but the file vanished
        Path file = workspaceBase.resolve(USER_ID).resolve(APP_ID).resolve("attachments")
                .resolve(uploaded.getId() + ".png");
        Files.delete(file);
        assertA020018(() -> service.read(room, uploaded.getId()));

        // a tampered storage name that escapes the attachments directory is rejected
        rows.put("att-traversal", row("att-traversal", APP_ID, USER_ID, "../output/evil.png"));
        assertA020018(() -> service.read(room, "att-traversal"));
    }

    // ------------------------------------------------------------------
    // delete
    // ------------------------------------------------------------------

    @Test
    void deleteRemovesTheRowAndFileAndIsIdempotentForMissingOrForeignAttachments() {
        AppAttachmentVO uploaded = service.upload(room, "参考图.png", pngBytes());
        Path file = workspaceBase.resolve(USER_ID).resolve(APP_ID).resolve("attachments")
                .resolve(uploaded.getId() + ".png");
        assertThat(file).exists();

        service.delete(room, uploaded.getId());

        assertThat(rows).doesNotContainKey(uploaded.getId());
        assertThat(file).doesNotExist();

        // deleting again / deleting unknown / blank ids is a silent no-op
        service.delete(room, uploaded.getId());
        service.delete(room, "att-missing");
        service.delete(room, "  ");
        service.delete(room, null);

        // an attachment of another app is never deleted through this app
        rows.put("att-other-app", row("att-other-app", "app-2", USER_ID, "att-other-app.png"));
        rows.put("att-other-user", row("att-other-user", APP_ID, OTHER_USER_ID, "att-other-user.png"));
        service.delete(room, "att-other-app");
        service.delete(room, "att-other-user");
        assertThat(rows).containsKeys("att-other-app", "att-other-user");
    }

    // ------------------------------------------------------------------
    // run submission resolution
    // ------------------------------------------------------------------

    @Test
    void resolveForRunKeepsRequestOrderAndDeduplicates() {
        AppAttachmentVO first = service.upload(room, "a.png", pngBytes());
        AppAttachmentVO second = service.upload(room, "b.jpg", jpegBytes());

        List<AppAttachmentVO> resolved = service.resolveForRun(room,
                List.of(" " + second.getId() + " ", first.getId(), second.getId(), ""));

        assertThat(resolved).extracting(AppAttachmentVO::getId).containsExactly(second.getId(), first.getId());
        assertThat(resolved).extracting(AppAttachmentVO::getFileName).containsExactly("b.jpg", "a.png");
        assertThat(service.resolveForRun(room, null)).isEmpty();
        assertThat(service.resolveForRun(room, List.of())).isEmpty();
    }

    @Test
    void resolveForRunRejectsMoreThanFourImagesWithA020008BeforeLookingThemUp() {
        List<String> fiveIds = List.of("id-1", "id-2", "id-3", "id-4", "id-5");

        assertThatThrownBy(() -> service.resolveForRun(room, fiveIds))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> {
                    assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020008");
                    assertThat(((ClientException) ex).getErrorMessage()).isEqualTo("每次最多添加 4 张图片");
                });
        // the count is checked before any ownership lookup (none of these ids exist)
        verify(attachmentMapper, never()).selectById(anyString());
    }

    @Test
    void resolveForRunRejectsMissingOrForeignAttachmentsWithA020018() {
        rows.put("att-other-app", row("att-other-app", "app-2", USER_ID, "att-other-app.png"));
        rows.put("att-other-user", row("att-other-user", APP_ID, OTHER_USER_ID, "att-other-user.png"));

        for (String id : new String[]{"att-missing", "att-other-app", "att-other-user"}) {
            assertThatThrownBy(() -> service.resolveForRun(room, List.of(id)))
                    .as("id=%s", id)
                    .isInstanceOf(ClientException.class)
                    .satisfies(ex -> {
                        assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020018");
                        assertThat(((ClientException) ex).getErrorMessage())
                                .isEqualTo("所选图片不存在或已失效，请重新上传");
                    });
        }
    }

    // ------------------------------------------------------------------
    // run execution payloads
    // ------------------------------------------------------------------

    @Test
    void loadPayloadsForRunReadsBytesInSnapshotOrderAndFailsWithA020018WhenRowOrFileIsGone() throws IOException {
        AppAttachmentVO first = service.upload(room, "a.png", pngBytes());
        AppAttachmentVO second = service.upload(room, "b.jpg", jpegBytes());
        List<AppAttachmentVO> snapshots = service.resolveForRun(room, List.of(second.getId(), first.getId()));

        List<AttachmentPayload> payloads = service.loadPayloadsForRun(room, snapshots);

        assertThat(payloads).hasSize(2);
        assertThat(payloads.get(0).fileName()).isEqualTo("b.jpg");
        assertThat(payloads.get(0).mimeType()).isEqualTo("image/jpeg");
        assertThat(payloads.get(0).bytes()).isEqualTo(jpegBytes());
        assertThat(payloads.get(1).fileName()).isEqualTo("a.png");
        assertThat(payloads.get(1).mimeType()).isEqualTo("image/png");
        assertThat(payloads.get(1).bytes()).isEqualTo(pngBytes());
        assertThat(service.loadPayloadsForRun(room, null)).isEmpty();
        assertThat(service.loadPayloadsForRun(room, List.of())).isEmpty();

        // row removed after submission -> clear run-level error
        rows.remove(first.getId());
        assertThatThrownBy(() -> service.loadPayloadsForRun(room, snapshots))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> {
                    assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020018");
                    assertThat(((ClientException) ex).getErrorMessage()).isEqualTo("用户上传的图片不存在或已失效");
                });

        // row restored but the file removed -> same error
        rows.put(first.getId(), row(first.getId(), APP_ID, USER_ID, first.getId() + ".png"));
        Files.delete(workspaceBase.resolve(USER_ID).resolve(APP_ID).resolve("attachments")
                .resolve(first.getId() + ".png"));
        assertThatThrownBy(() -> service.loadPayloadsForRun(room, snapshots))
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> {
                    assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020018");
                    assertThat(((ClientException) ex).getErrorMessage()).isEqualTo("用户上传的图片不存在或已失效");
                });
    }

    // ------------------------------------------------------------------
    // snapshot (de)serialization
    // ------------------------------------------------------------------

    @Test
    void toJsonAndParseSnapshotsRoundTripAndTolerateBadInput() {
        AppAttachmentVO first = AppAttachmentVO.builder()
                .id("att-1").fileName("参考图.png").mimeType("image/png").sizeBytes(12345L).build();
        AppAttachmentVO second = AppAttachmentVO.builder()
                .id("att-2").fileName("second.webp").mimeType("image/webp").sizeBytes(99L).build();
        List<AppAttachmentVO> snapshots = new ArrayList<>(Arrays.asList(first, second));

        String json = service.toJson(snapshots);

        assertThat(json).contains("\"id\":\"att-1\"").contains("\"fileName\":\"参考图.png\"")
                .contains("\"mimeType\":\"image/png\"").contains("\"sizeBytes\":12345");
        assertThat(service.parseSnapshots(json)).containsExactly(first, second);

        assertThat(service.toJson(null)).isNull();
        assertThat(service.toJson(List.of())).isNull();
        assertThat(service.parseSnapshots(null)).isEmpty();
        assertThat(service.parseSnapshots("  ")).isEmpty();
        assertThat(service.parseSnapshots("[]")).isEmpty();
        assertThat(service.parseSnapshots("{not-json")).isEmpty();
        assertThat(service.parseSnapshots("{}")).isEmpty();
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    private void assertA020018(org.assertj.core.api.ThrowableAssert.ThrowingCallable action) {
        assertThatThrownBy(action)
                .isInstanceOf(ClientException.class)
                .satisfies(ex -> assertThat(((ClientException) ex).getErrorCode()).isEqualTo("A020018"));
    }

    private static AppAttachmentDO row(String id, String roomId, String userId, String storageName) {
        return AppAttachmentDO.builder()
                .id(id)
                .roomId(roomId)
                .userId(userId)
                .fileName("file.png")
                .mimeType("image/png")
                .sizeBytes(10L)
                .storageName(storageName)
                .createTime(new java.util.Date())
                .build();
    }

    private static AppAttachmentDO copy(AppAttachmentDO source) {
        if (source == null) {
            return null;
        }
        return AppAttachmentDO.builder()
                .id(source.getId())
                .roomId(source.getRoomId())
                .userId(source.getUserId())
                .conversationId(source.getConversationId())
                .fileName(source.getFileName())
                .mimeType(source.getMimeType())
                .sizeBytes(source.getSizeBytes())
                .storageName(source.getStorageName())
                .createTime(source.getCreateTime())
                .build();
    }

    private static byte[] pngBytes() {
        return new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x01, 0x02};
    }

    private static byte[] jpegBytes() {
        return new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0x01, 0x02};
    }

    private static byte[] gifBytes() {
        return "GIF89a\u0001\u0002".getBytes(StandardCharsets.ISO_8859_1);
    }

    private static byte[] webpBytes() {
        return "RIFF\u0000\u0000\u0000\u0000WEBPVP8 ".getBytes(StandardCharsets.ISO_8859_1);
    }

    private static byte[] pngBytesOfSize(int size) {
        byte[] bytes = new byte[size];
        byte[] magic = pngBytes();
        System.arraycopy(magic, 0, bytes, 0, magic.length);
        return bytes;
    }
}
