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
package com.hh.ai.app.support;

import com.hh.ai.framework.exception.ClientException;
import com.hh.ai.framework.exception.ServiceException;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AppSnapshotSupportTest {

    private static final String EMPTY_TREE_HASH = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";

    @TempDir
    Path tempDir;

    private final AppSnapshotSupport support = new AppSnapshotSupport();

    // ------------------------------------------------------------------
    // 树哈希
    // ------------------------------------------------------------------

    @Test
    void computeTreeStatsMatchesDocumentedHashAlgorithm() throws Exception {
        Path root = tempDir.resolve("app-hash");
        write(root, "a.txt", "hello");
        write(root, "dir/b.txt", "world");
        Files.createDirectories(root.resolve("empty-dir")); // 空目录不计入哈希/统计

        String fileHexA = sha256Hex(("a.txt\u0000" + "hello").getBytes(StandardCharsets.UTF_8));
        String fileHexB = sha256Hex(("dir/b.txt\u0000" + "world").getBytes(StandardCharsets.UTF_8));
        String expectedTreeHash = sha256Hex(("a.txt:" + fileHexA + "\ndir/b.txt:" + fileHexB + "\n")
                .getBytes(StandardCharsets.UTF_8));

        TreeStats stats = support.computeTreeStats(root);

        assertThat(stats.treeHash()).isEqualTo(expectedTreeHash);
        assertThat(stats.treeHash()).hasSize(64).matches("[0-9a-f]{64}");
        assertThat(stats.fileCount()).isEqualTo(2);
        assertThat(stats.sizeBytes()).isEqualTo(10L);
    }

    @Test
    void treeHashIsIndependentOfCreationOrderTimestampsAndExcludedArtifacts() throws Exception {
        Path first = tempDir.resolve("tree-first");
        write(first, "index.html", "<html>hi</html>");
        write(first, "src/App.tsx", "export default 1;");
        write(first, "src/lib/util.ts", "export const x = 1;");
        write(first, "package.json", "{}");

        Path second = tempDir.resolve("tree-second");
        // 逆序创建、不同 mtime，并加入各种应排除的目录/文件
        write(second, "package.json", "{}");
        write(second, "src/lib/util.ts", "export const x = 1;");
        write(second, "src/App.tsx", "export default 1;");
        write(second, "index.html", "<html>hi</html>");
        write(second, "node_modules/pkg/index.js", "module.exports = 1;");
        write(second, ".vite/deps/chunk.js", "// cache");
        write(second, "dist/assets/app.js", "// build");
        write(second, ".git/HEAD", "ref: refs/heads/main");
        write(second, "coverage/lcov.info", "TN:");
        write(second, ".turbo/cache.json", "{}");
        write(second, ".next/build-manifest.json", "{}");
        write(second, ".notes.json", "{\"note\":\"internal\"}");
        write(second, "src/.notes.json", "{\"note\":\"internal\"}");
        write(second, ".DS_Store", "junk");
        write(second, "src/.DS_Store", "junk");
        write(second, "nested/node_modules/deep.js", "x");

        setModified(first.resolve("index.html"), 1_000L);
        setModified(second.resolve("index.html"), 9_000_000_000L);
        setModified(second.resolve("package.json"), 123_456L);

        TreeStats firstStats = support.computeTreeStats(first);
        TreeStats secondStats = support.computeTreeStats(second);

        assertThat(secondStats.treeHash()).isEqualTo(firstStats.treeHash());
        assertThat(secondStats.fileCount()).isEqualTo(firstStats.fileCount()).isEqualTo(4);
        assertThat(secondStats.sizeBytes()).isEqualTo(firstStats.sizeBytes());
    }

    @Test
    void treeHashChangesWithContentPathAndFileSet() throws Exception {
        Path root = tempDir.resolve("tree-change");
        write(root, "a.txt", "alpha");
        write(root, "b.txt", "beta");
        TreeStats baseline = support.computeTreeStats(root);

        write(root, "a.txt", "alpha!");
        TreeStats contentChanged = support.computeTreeStats(root);
        assertThat(contentChanged.treeHash()).isNotEqualTo(baseline.treeHash());
        assertThat(contentChanged.fileCount()).isEqualTo(2);
        assertThat(contentChanged.sizeBytes()).isEqualTo(10L);

        write(root, "a.txt", "alpha");
        assertThat(support.computeTreeStats(root).treeHash()).isEqualTo(baseline.treeHash());

        Files.move(root.resolve("b.txt"), root.resolve("c.txt"));
        TreeStats renamed = support.computeTreeStats(root);
        assertThat(renamed.treeHash()).isNotEqualTo(baseline.treeHash());
        assertThat(renamed.fileCount()).isEqualTo(2);

        write(root, "d.txt", "delta");
        TreeStats added = support.computeTreeStats(root);
        assertThat(added.treeHash()).isNotEqualTo(renamed.treeHash());
        assertThat(added.fileCount()).isEqualTo(3);

        Files.delete(root.resolve("d.txt"));
        assertThat(support.computeTreeStats(root).treeHash()).isEqualTo(renamed.treeHash());
    }

    // ------------------------------------------------------------------
    // 排除规则
    // ------------------------------------------------------------------

    @Test
    void isExcludedMatchesConfiguredSegments() {
        List<String> excluded = List.of(
                "node_modules/pkg/index.js",
                "a/node_modules/b.js",
                "node_modules",
                ".vite/deps/chunk.js",
                "dist/index.html",
                "src/dist/bundle.js",
                ".git/HEAD",
                "coverage/lcov.info",
                ".turbo/cache",
                ".next/server/app.js",
                ".notes.json",
                "src/.notes.json",
                "a/b/.notes.json",
                ".DS_Store",
                "src/.DS_Store",
                "sub\\node_modules\\win.js",
                "./node_modules/x.js");
        for (String path : excluded) {
            assertThat(support.isExcluded(path)).as("excluded: %s", path).isTrue();
        }

        List<String> kept = List.of(
                "src/main.tsx",
                "notes.json",
                "src/notes.json",
                "distribution/app.js",
                "node_modules_backup/x.js",
                "dist.md",
                "src/.notes.json.bak",
                ".vitex/a.js",
                "a/b/c.ts",
                "");
        for (String path : kept) {
            assertThat(support.isExcluded(path)).as("kept: %s", path).isFalse();
        }
        assertThat(support.isExcluded(null)).isFalse();
    }

    // ------------------------------------------------------------------
    // 快照往返
    // ------------------------------------------------------------------

    @Test
    void snapshotRoundTripRestoresFilesDirectoriesAndEmptyDirectories() throws Exception {
        Path appRoot = tempDir.resolve("app-roundtrip");
        String appTsx = "export default function App() {\n  return <div>你好 🚀</div>;\n}\n";
        String unicodeMarkdown = "# 中文文档\n\n内容 🚀\n";
        byte[] binary = new byte[256];
        for (int i = 0; i < binary.length; i++) {
            binary[i] = (byte) i;
        }
        write(appRoot, "index.html", "<!doctype html><html><body>你好</body></html>");
        write(appRoot, "package.json", "{\"name\":\"demo\"}");
        write(appRoot, "src/main.tsx", "console.log('hi');\n");
        write(appRoot, "src/App.tsx", appTsx);
        write(appRoot, "src/components/Card.tsx", "export const Card = () => null;\n");
        writeBytes(appRoot, "src/assets/logo.bin", binary);
        write(appRoot, "docs/说明.md", unicodeMarkdown);
        Files.createDirectories(appRoot.resolve("public/empty"));
        Files.createDirectories(appRoot.resolve("src/empty-dir"));

        TreeStats before = support.computeTreeStats(appRoot);
        assertThat(before.fileCount()).isEqualTo(7);

        Path snapshotFile = tempDir.resolve("snapshots/v1/snap.tar.gz"); // 父目录不存在，应自动创建
        SnapshotResult created = support.createSnapshot(appRoot, snapshotFile);

        assertThat(snapshotFile).isRegularFile();
        assertThat(created.treeHash()).isEqualTo(before.treeHash());
        assertThat(created.fileCount()).isEqualTo(7);
        assertThat(created.sizeBytes()).isEqualTo(before.sizeBytes());
        assertThat(created.archiveBytes()).isEqualTo(Files.size(snapshotFile));
        assertThat(created.archiveBytes()).isPositive();
        assertThat(created.toTreeStats()).isEqualTo(before);
        assertThat(created.stats()).isEqualTo(before);

        // targetDir 不存在：自动 mkdirs + 校验通过
        Path target = tempDir.resolve("restore/target");
        assertThat(target).doesNotExist();
        TreeStats restored = support.restoreSnapshot(snapshotFile, created.treeHash(), target);

        assertThat(restored).isEqualTo(before);
        assertThat(restored.treeHash()).isEqualTo(created.treeHash());
        assertThat(restored.fileCount()).isEqualTo(7);
        assertThat(restored.sizeBytes()).isEqualTo(created.sizeBytes());

        assertThat(Files.readString(target.resolve("index.html"))).isEqualTo("<!doctype html><html><body>你好</body></html>");
        assertThat(Files.readString(target.resolve("src/App.tsx"))).isEqualTo(appTsx);
        assertThat(Files.readString(target.resolve("src/components/Card.tsx")))
                .isEqualTo("export const Card = () => null;\n");
        assertThat(Files.readAllBytes(target.resolve("src/assets/logo.bin"))).isEqualTo(binary);
        assertThat(Files.readString(target.resolve("docs/说明.md"))).isEqualTo(unicodeMarkdown);
        assertThat(target.resolve("public/empty")).isDirectory();
        assertThat(target.resolve("src/empty-dir")).isDirectory();
        assertThat(support.computeTreeStats(target)).isEqualTo(before);

        // 已存在的空目录也可作为目标
        Path existingEmpty = Files.createDirectories(tempDir.resolve("restore-existing-empty"));
        TreeStats restoredIntoExisting = support.restoreSnapshot(snapshotFile, created.treeHash(), existingEmpty);
        assertThat(restoredIntoExisting).isEqualTo(before);
        assertThat(Files.readString(existingEmpty.resolve("src/main.tsx"))).isEqualTo("console.log('hi');\n");

        // 空白 expectedTreeHash 表示不校验，仍返回实际统计
        Path uncheckedTarget = tempDir.resolve("restore-unchecked");
        TreeStats unchecked = support.restoreSnapshot(snapshotFile, "  ", uncheckedTarget);
        assertThat(unchecked).isEqualTo(before);
    }

    @Test
    void snapshotIsByteDeterministicForEquivalentTrees() throws Exception {
        Path first = tempDir.resolve("det-first");
        write(first, "b.txt", "bravo");
        write(first, "a.txt", "alpha");
        write(first, "dir/c.txt", "charlie");

        Path second = tempDir.resolve("det-second");
        write(second, "dir/c.txt", "charlie");
        write(second, "a.txt", "alpha");
        write(second, "b.txt", "bravo");
        write(second, "node_modules/x.js", "ignored");
        write(second, ".notes.json", "{}");
        setModified(first.resolve("a.txt"), 1_000L);
        setModified(second.resolve("a.txt"), 8_000_000_000L);

        Path snapshotFirst = tempDir.resolve("det/s1.tar.gz");
        Path snapshotSecond = tempDir.resolve("det/s2.tar.gz");
        SnapshotResult firstResult = support.createSnapshot(first, snapshotFirst);
        SnapshotResult secondResult = support.createSnapshot(second, snapshotSecond);

        assertThat(firstResult).isEqualTo(secondResult);
        assertThat(Files.readAllBytes(snapshotSecond)).isEqualTo(Files.readAllBytes(snapshotFirst));

        // 覆盖写已有快照文件也应成功且内容一致
        SnapshotResult overwritten = support.createSnapshot(first, snapshotFirst);
        assertThat(overwritten).isEqualTo(firstResult);
        assertThat(Files.readAllBytes(snapshotFirst)).isEqualTo(Files.readAllBytes(snapshotSecond));
    }

    @Test
    void snapshotExcludesInternalArtifacts() throws Exception {
        Path appRoot = tempDir.resolve("app-excluded");
        write(appRoot, "src/App.tsx", "console.log('app');");
        write(appRoot, "node_modules/pkg/index.js", "module.exports = 1;");
        write(appRoot, ".vite/deps/chunk.js", "cache");
        write(appRoot, "dist/bundle.js", "bundle");
        write(appRoot, ".git/HEAD", "ref");
        write(appRoot, "coverage/lcov.info", "TN:");
        write(appRoot, ".turbo/cache.json", "{}");
        write(appRoot, ".next/manifest.json", "{}");
        write(appRoot, ".notes.json", "{\"note\":\"internal\"}");
        write(appRoot, "src/.notes.json", "{\"note\":\"internal\"}");
        write(appRoot, ".DS_Store", "junk");
        write(appRoot, "src/.DS_Store", "junk");

        Path snapshotFile = tempDir.resolve("snap-excluded/app.tar.gz");
        SnapshotResult result = support.createSnapshot(appRoot, snapshotFile);

        assertThat(result.fileCount()).isEqualTo(1);
        assertThat(result.treeHash()).isEqualTo(support.computeTreeStats(appRoot).treeHash());

        byte[] rawTar = gunzip(snapshotFile);
        String rawAsLatin1 = new String(rawTar, StandardCharsets.ISO_8859_1);
        assertThat(rawAsLatin1).contains("src/App.tsx");
        assertThat(rawAsLatin1).doesNotContain("node_modules")
                .doesNotContain(".vite")
                .doesNotContain("dist/")
                .doesNotContain(".git")
                .doesNotContain("coverage")
                .doesNotContain(".turbo")
                .doesNotContain(".next")
                .doesNotContain(".notes.json")
                .doesNotContain(".DS_Store");

        Path target = tempDir.resolve("restore-excluded");
        TreeStats restored = support.restoreSnapshot(snapshotFile, result.treeHash(), target);
        assertThat(restored.fileCount()).isEqualTo(1);

        List<String> restoredPaths = listRelativePaths(target);
        assertThat(restoredPaths).containsExactly("src", "src/App.tsx");
        assertThat(target.resolve("node_modules")).doesNotExist();
        assertThat(target.resolve("dist")).doesNotExist();
        assertThat(target.resolve(".notes.json")).doesNotExist();
        assertThat(target.resolve("src/.DS_Store")).doesNotExist();
    }

    // ------------------------------------------------------------------
    // 校验失败 / 篡改
    // ------------------------------------------------------------------

    @Test
    void restoreRejectsHashMismatchAndCleansTarget() throws Exception {
        Path appRoot = tempDir.resolve("app-tamper");
        write(appRoot, "src/App.tsx", "version-one");
        Path snapshotV1 = tempDir.resolve("snap-v1.tar.gz");
        SnapshotResult v1 = support.createSnapshot(appRoot, snapshotV1);

        // 内容变化后生成 v2 快照（哈希不同）
        write(appRoot, "src/App.tsx", "version-two-tampered");
        Path snapshotV2 = tempDir.resolve("snap-v2.tar.gz");
        SnapshotResult v2 = support.createSnapshot(appRoot, snapshotV2);
        assertThat(v2.treeHash()).isNotEqualTo(v1.treeHash());

        // 目标目录原本不存在：校验失败后不应留下半成品（目录被清理）
        Path targetNotExisted = tempDir.resolve("restore-mismatch-new");
        assertThatThrownBy(() -> support.restoreSnapshot(snapshotV2, v1.treeHash(), targetNotExisted))
                .isInstanceOf(ServiceException.class)
                .hasMessageContaining("版本快照校验失败");
        assertThat(targetNotExisted).doesNotExist();

        // 目标目录原本为空目录：校验失败后清空内容、保留空目录
        Path targetExisted = Files.createDirectories(tempDir.resolve("restore-mismatch-empty"));
        assertThatThrownBy(() -> support.restoreSnapshot(snapshotV2, v1.treeHash(), targetExisted))
                .isInstanceOf(ServiceException.class)
                .hasMessageContaining("版本快照校验失败");
        assertThat(targetExisted).isDirectory();
        assertThat(Files.list(targetExisted)).isEmpty();

        // 任意错误 hash 同样被拒
        Path targetWrongHash = tempDir.resolve("restore-wrong-hash");
        assertThatThrownBy(() -> support.restoreSnapshot(snapshotV1, "0".repeat(64), targetWrongHash))
                .isInstanceOf(ServiceException.class)
                .hasMessageContaining("版本快照校验失败");
        assertThat(targetWrongHash).doesNotExist();

        // 正确 hash 仍可恢复
        Path targetOk = tempDir.resolve("restore-ok");
        TreeStats restored = support.restoreSnapshot(snapshotV2, v2.treeHash(), targetOk);
        assertThat(restored.treeHash()).isEqualTo(v2.treeHash());
        assertThat(Files.readString(targetOk.resolve("src/App.tsx"))).isEqualTo("version-two-tampered");
    }

    // ------------------------------------------------------------------
    // 恶意 / 损坏归档
    // ------------------------------------------------------------------

    @Test
    void restoreRejectsTraversalAndAbsolutePaths() throws Exception {
        assertMaliciousEntryRejected("../evil.txt", '0', bytes("evil"));
        assertMaliciousEntryRejected("a/../../evil.txt", '0', bytes("evil"));
        assertMaliciousEntryRejected("/abs/evil.txt", '0', bytes("evil"));
        assertMaliciousEntryRejected("a\\..\\evil.txt", '0', bytes("evil"));
        assertMaliciousEntryRejected("C:\\evil.txt", '0', bytes("evil"));
        assertMaliciousEntryRejected("C:evil.txt", '0', bytes("evil"));
        assertMaliciousEntryRejected("a/./b.txt", '0', bytes("evil"));
        assertMaliciousEntryRejected("a//b.txt", '0', bytes("evil"));
        assertMaliciousEntryRejected("../evildir/", '5', null);
        assertMaliciousEntryRejected("..", '0', bytes("evil"));

        // 前面有合法条目、随后出现恶意条目：整个恢复失败且目标被清理，不留下部分文件
        Path target = tempDir.resolve("restore-partial");
        Path archive = tempDir.resolve("malicious-partial.tar.gz");
        writeRawTarGz(archive,
                new RawEntry("ok.txt", '0', bytes("ok")),
                new RawEntry("../evil.txt", '0', bytes("evil")));
        assertThatThrownBy(() -> support.restoreSnapshot(archive, null, target))
                .isInstanceOf(ServiceException.class)
                .hasMessageContaining("非法路径");
        assertThat(target).doesNotExist();
        assertThat(tempDir.resolve("evil.txt")).doesNotExist();
    }

    @Test
    void restoreRejectsExcludedPathsInsideArchive() throws Exception {
        assertMaliciousEntryRejected("node_modules/evil.js", '0', bytes("evil"));
        assertMaliciousEntryRejected("src/node_modules/evil.js", '0', bytes("evil"));
        assertMaliciousEntryRejected(".git/config", '0', bytes("evil"));
        assertMaliciousEntryRejected("dist/app.js", '0', bytes("evil"));
        assertMaliciousEntryRejected(".notes.json", '0', bytes("internal"));
        assertMaliciousEntryRejected("src/.DS_Store", '0', bytes("junk"));
        assertMaliciousEntryRejected(".vite/deps/x.js", '0', bytes("cache"));
    }

    @Test
    void restoreRejectsSymlinkAndHardlinkEntries() throws Exception {
        assertEntryTypeRejected("link", '2', null);
        assertEntryTypeRejected("hardlink", '1', null);
        assertEntryTypeRejected("fifo", '6', null);
        assertEntryTypeRejected("chardev", '3', null);
    }

    @Test
    void restoreRejectsCorruptTruncatedOrMissingArchives() throws Exception {
        // 缺失快照
        Path target = tempDir.resolve("restore-missing");
        assertThatThrownBy(() -> support.restoreSnapshot(tempDir.resolve("no-such.tar.gz"), "abc", target))
                .isInstanceOf(ServiceException.class)
                .hasMessageContaining("版本快照不存在");
        assertThat(target).doesNotExist();

        // 非 gzip 内容
        Path garbage = tempDir.resolve("garbage.tar.gz");
        Files.writeString(garbage, "this is not a tar.gz archive");
        Path garbageTarget = tempDir.resolve("restore-garbage");
        assertThatThrownBy(() -> support.restoreSnapshot(garbage, null, garbageTarget))
                .isInstanceOf(ServiceException.class)
                .hasMessageContaining("版本快照文件损坏或格式非法");
        assertThat(garbageTarget).doesNotExist();

        // 合法快照被截断
        Path appRoot = tempDir.resolve("app-truncate");
        write(appRoot, "a.txt", "x".repeat(4000) + "y".repeat(4000));
        Path valid = tempDir.resolve("valid.tar.gz");
        SnapshotResult result = support.createSnapshot(appRoot, valid);
        byte[] validBytes = Files.readAllBytes(valid);
        Path truncated = tempDir.resolve("truncated.tar.gz");
        Files.write(truncated, Arrays.copyOf(validBytes, validBytes.length / 2));
        Path truncatedTarget = tempDir.resolve("restore-truncated");
        assertThatThrownBy(() -> support.restoreSnapshot(truncated, result.treeHash(), truncatedTarget))
                .isInstanceOf(ServiceException.class)
                .hasMessageContaining("版本快照文件损坏或格式非法");
        assertThat(truncatedTarget).doesNotExist();

        // 校验和错误
        Path badChecksum = tempDir.resolve("bad-checksum.tar.gz");
        writeCorruptChecksumTarGz(badChecksum);
        Path badChecksumTarget = tempDir.resolve("restore-bad-checksum");
        assertThatThrownBy(() -> support.restoreSnapshot(badChecksum, null, badChecksumTarget))
                .isInstanceOf(ServiceException.class)
                .hasMessageContaining("版本快照文件损坏或格式非法");
        assertThat(badChecksumTarget).doesNotExist();
    }

    @Test
    void restoreRejectsNonEmptyOrNonDirectoryTarget() throws Exception {
        Path appRoot = tempDir.resolve("app-target-check");
        write(appRoot, "a.txt", "alpha");
        Path snapshot = tempDir.resolve("target-check.tar.gz");
        SnapshotResult result = support.createSnapshot(appRoot, snapshot);

        Path nonEmpty = Files.createDirectories(tempDir.resolve("non-empty-target"));
        Files.writeString(nonEmpty.resolve("existing.txt"), "keep-me");
        assertThatThrownBy(() -> support.restoreSnapshot(snapshot, result.treeHash(), nonEmpty))
                .isInstanceOf(ClientException.class)
                .hasMessageContaining("恢复目标目录必须为空");
        assertThat(nonEmpty.resolve("existing.txt")).exists();

        Path regularFile = tempDir.resolve("target-is-file");
        Files.writeString(regularFile, "file");
        assertThatThrownBy(() -> support.restoreSnapshot(snapshot, result.treeHash(), regularFile))
                .isInstanceOf(ClientException.class)
                .hasMessageContaining("恢复目标路径不是目录");
        assertThat(Files.readString(regularFile)).isEqualTo("file");
    }

    // ------------------------------------------------------------------
    // 长路径（ustar prefix）
    // ------------------------------------------------------------------

    @Test
    void supportsLongPathsViaUstarPrefix() throws Exception {
        String longRelative = "deep/" + "a".repeat(55) + "/" + "b".repeat(55) + "/file.txt";
        assertThat(longRelative.length()).isGreaterThan(100);

        Path appRoot = tempDir.resolve("app-long");
        write(appRoot, longRelative, "long-path-content");
        TreeStats before = support.computeTreeStats(appRoot);

        Path snapshot = tempDir.resolve("long-path.tar.gz");
        SnapshotResult result = support.createSnapshot(appRoot, snapshot);
        assertThat(result.treeHash()).isEqualTo(before.treeHash());

        byte[] rawTar = gunzip(snapshot);
        String raw = new String(rawTar, StandardCharsets.ISO_8859_1);
        assertThat(raw).contains("file.txt");
        assertThat(raw).contains("deep/");

        Path target = tempDir.resolve("restore-long");
        TreeStats restored = support.restoreSnapshot(snapshot, result.treeHash(), target);
        assertThat(restored).isEqualTo(before);
        assertThat(Files.readString(target.resolve(longRelative))).isEqualTo("long-path-content");
    }

    @Test
    void tarHeaderUsesPrefixOnlyWhenNeededAndRejectsUnrepresentablePaths() {
        // 恰好 100 字节：直接放 name 字段，不使用 prefix
        String exactly100 = "x".repeat(96) + ".txt";
        assertThat(exactly100.getBytes(StandardCharsets.UTF_8)).hasSize(100);
        byte[] header100 = AppSnapshotSupport.buildTarHeader(exactly100, 3, '0');
        assertThat(new String(header100, 0, 100, StandardCharsets.UTF_8)).isEqualTo(exactly100);
        assertThat(header100[345]).isZero();

        // 超过 100 字节：拆分为 prefix + name
        String longName = "deep/" + "a".repeat(55) + "/" + "b".repeat(55) + "/file.txt";
        byte[] headerLong = AppSnapshotSupport.buildTarHeader(longName, 3, '0');
        String nameField = readCString(headerLong, 0, 100);
        String prefixField = readCString(headerLong, 345, 155);
        assertThat(nameField).isEqualTo("file.txt");
        assertThat(prefixField).isEqualTo("deep/" + "a".repeat(55) + "/" + "b".repeat(55));
        assertThat(headerLong[257]).isEqualTo((byte) 'u');

        // 无斜杠且超过 100 字节：无法表示
        assertThatThrownBy(() -> AppSnapshotSupport.buildTarHeader("y".repeat(101), 0, '0'))
                .isInstanceOf(ClientException.class)
                .hasMessageContaining("文件路径过长");

        // 总长 > 255 / 无法在斜杠处拆分：拒绝
        String tooLong = "a".repeat(90) + "/" + "b".repeat(90) + "/" + "c".repeat(90) + "/file.txt";
        assertThat(tooLong.getBytes(StandardCharsets.UTF_8).length).isGreaterThan(256);
        assertThatThrownBy(() -> AppSnapshotSupport.buildTarHeader(tooLong, 0, '0'))
                .isInstanceOf(ClientException.class)
                .hasMessageContaining("文件路径过长");

        String unsplittable = "a".repeat(80) + "/" + "b".repeat(80) + "/" + "c".repeat(80) + "/file.txt";
        assertThat(unsplittable.getBytes(StandardCharsets.UTF_8).length).isBetween(200, 256);
        assertThatThrownBy(() -> AppSnapshotSupport.buildTarHeader(unsplittable, 0, '0'))
                .isInstanceOf(ClientException.class)
                .hasMessageContaining("文件路径过长");
    }

    // ------------------------------------------------------------------
    // 空目录 / 缺失目录 / 符号链接
    // ------------------------------------------------------------------

    @Test
    void handlesEmptyAndMissingAppRoots() throws Exception {
        Path emptyRoot = Files.createDirectories(tempDir.resolve("empty-app"));
        TreeStats emptyStats = support.computeTreeStats(emptyRoot);

        assertThat(emptyStats.treeHash()).isEqualTo(EMPTY_TREE_HASH);
        assertThat(emptyStats.fileCount()).isZero();
        assertThat(emptyStats.sizeBytes()).isZero();

        Path snapshot = tempDir.resolve("empty-snap/empty.tar.gz");
        SnapshotResult result = support.createSnapshot(emptyRoot, snapshot);
        assertThat(result.treeHash()).isEqualTo(EMPTY_TREE_HASH);
        assertThat(result.fileCount()).isZero();
        assertThat(result.sizeBytes()).isZero();
        assertThat(result.archiveBytes()).isPositive();

        Path target = tempDir.resolve("restore-empty");
        TreeStats restored = support.restoreSnapshot(snapshot, EMPTY_TREE_HASH, target);
        assertThat(restored).isEqualTo(emptyStats);
        assertThat(target).isDirectory();
        assertThat(listRelativePaths(target)).isEmpty();

        // 缺失目录：computeTreeStats 按空树处理（供恢复流程判断），createSnapshot 严格报错
        Path missing = tempDir.resolve("missing-app");
        assertThat(support.computeTreeStats(missing)).isEqualTo(emptyStats);
        assertThat(support.computeTreeStats(null)).isEqualTo(emptyStats);
        TreeStats notADirectory = support.computeTreeStats(Files.writeString(tempDir.resolve("plain-file.txt"), "x"));
        assertThat(notADirectory).isEqualTo(emptyStats);

        Path snapshotForMissing = tempDir.resolve("missing-snap.tar.gz");
        assertThatThrownBy(() -> support.createSnapshot(missing, snapshotForMissing))
                .isInstanceOf(ClientException.class)
                .hasMessageContaining("应用目录不存在");
        assertThat(snapshotForMissing).doesNotExist();
        assertThatThrownBy(() -> support.createSnapshot(null, snapshotForMissing))
                .isInstanceOf(ClientException.class)
                .hasMessageContaining("应用目录不存在");
        assertThatThrownBy(() -> support.createSnapshot(emptyRoot, null))
                .isInstanceOf(ClientException.class)
                .hasMessageContaining("快照文件路径不能为空");
    }

    @Test
    void skipsSymbolicLinksToFilesAndDirectories() throws Exception {
        Path outside = Files.createDirectories(tempDir.resolve("outside-secret"));
        Files.writeString(outside.resolve("secret.txt"), "do-not-snapshot");
        Path appRoot = Files.createDirectories(tempDir.resolve("app-symlink"));
        write(appRoot, "real.txt", "real-content");
        try {
            Files.createSymbolicLink(appRoot.resolve("link.txt"), outside.resolve("secret.txt"));
            Files.createSymbolicLink(appRoot.resolve("linkdir"), outside);
        } catch (IOException | UnsupportedOperationException ex) {
            Assumptions.assumeTrue(false, "Symbolic links are not supported in this environment: " + ex.getMessage());
        }

        TreeStats stats = support.computeTreeStats(appRoot);
        assertThat(stats.fileCount()).isEqualTo(1);

        Path snapshot = tempDir.resolve("symlink.tar.gz");
        SnapshotResult result = support.createSnapshot(appRoot, snapshot);
        assertThat(result.fileCount()).isEqualTo(1);

        String rawTar = new String(gunzip(snapshot), StandardCharsets.ISO_8859_1);
        assertThat(rawTar).contains("real.txt").doesNotContain("secret.txt").doesNotContain("link.txt");

        Path target = tempDir.resolve("restore-symlink");
        TreeStats restored = support.restoreSnapshot(snapshot, result.treeHash(), target);
        assertThat(restored.fileCount()).isEqualTo(1);
        assertThat(Files.readString(target.resolve("real.txt"))).isEqualTo("real-content");
        assertThat(target.resolve("link.txt")).doesNotExist();
        assertThat(target.resolve("linkdir")).doesNotExist();
    }

    // ------------------------------------------------------------------
    // 恶意归档断言辅助
    // ------------------------------------------------------------------

    private void assertMaliciousEntryRejected(String entryName, char type, byte[] data) throws Exception {
        String suffix = Integer.toHexString(entryName.hashCode());
        Path archive = tempDir.resolve("malicious-" + suffix + ".tar.gz");
        writeRawTarGz(archive, new RawEntry(entryName, type, data));

        Path target = tempDir.resolve("restore-malicious-" + suffix);
        assertThatThrownBy(() -> support.restoreSnapshot(archive, null, target))
                .as("entry %s", entryName)
                .isInstanceOf(ServiceException.class)
                .hasMessageContaining("非法路径");
        assertThat(target).as("target cleaned for %s", entryName).doesNotExist();
        assertThat(tempDir.resolve("evil.txt")).doesNotExist();
        assertThat(tempDir.resolve("evildir")).doesNotExist();
    }

    private void assertEntryTypeRejected(String entryName, char type, byte[] data) throws Exception {
        String suffix = Integer.toHexString(entryName.hashCode());
        Path archive = tempDir.resolve("link-" + suffix + ".tar.gz");
        writeRawTarGz(archive, new RawEntry(entryName, type, data));

        Path target = tempDir.resolve("restore-link-" + suffix);
        assertThatThrownBy(() -> support.restoreSnapshot(archive, null, target))
                .as("entry %s type %s", entryName, type)
                .isInstanceOf(ServiceException.class)
                .hasMessageContaining("不支持的条目类型");
        assertThat(target).doesNotExist();
    }

    // ------------------------------------------------------------------
    // 物理文件辅助
    // ------------------------------------------------------------------

    private record RawEntry(String name, char type, byte[] data) {
    }

    private static void writeRawTarGz(Path file, RawEntry... entries) throws IOException {
        Path parent = file.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        try (OutputStream out = new GZIPOutputStream(Files.newOutputStream(file))) {
            for (RawEntry entry : entries) {
                AppSnapshotSupport.writeTarEntry(out, entry.name(), entry.type(), entry.data());
            }
            out.write(new byte[1024]);
        }
    }

    private static void writeCorruptChecksumTarGz(Path file) throws IOException {
        byte[] header = AppSnapshotSupport.buildTarHeader("bad.txt", 5, '0');
        header[148] ^= 0x01; // 破坏校验和字段
        try (OutputStream out = new GZIPOutputStream(Files.newOutputStream(file))) {
            out.write(header);
            out.write(bytes("hello"));
            out.write(new byte[512 - 5]);
            out.write(new byte[1024]);
        }
    }

    private static void write(Path root, String relative, String content) throws IOException {
        writeBytes(root, relative, content.getBytes(StandardCharsets.UTF_8));
    }

    private static void writeBytes(Path root, String relative, byte[] content) throws IOException {
        Path file = root.resolve(relative);
        Path parent = file.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        Files.write(file, content);
    }

    private static void setModified(Path file, long epochMillis) throws IOException {
        Files.setLastModifiedTime(file, FileTime.fromMillis(epochMillis));
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] gunzip(Path archive) throws IOException {
        try (GZIPInputStream in = new GZIPInputStream(Files.newInputStream(archive))) {
            return in.readAllBytes();
        }
    }

    private static String readCString(byte[] data, int offset, int maxLength) {
        int end = offset;
        int limit = Math.min(data.length, offset + maxLength);
        while (end < limit && data[end] != 0) {
            end++;
        }
        return new String(data, offset, end - offset, StandardCharsets.UTF_8);
    }

    private static List<String> listRelativePaths(Path root) throws IOException {
        List<String> paths = new ArrayList<>();
        try (var walk = Files.walk(root)) {
            for (Path path : walk.toList()) {
                if (path.equals(root)) {
                    continue;
                }
                Path relative = root.relativize(path);
                StringBuilder builder = new StringBuilder();
                for (int i = 0; i < relative.getNameCount(); i++) {
                    if (i > 0) {
                        builder.append('/');
                    }
                    builder.append(relative.getName(i).toString());
                }
                paths.add(builder.toString());
            }
        }
        paths.sort(String::compareTo);
        return paths;
    }

    private static String sha256Hex(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
