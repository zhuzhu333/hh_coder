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

import com.hh.ai.framework.errorcode.BaseErrorCode;
import com.hh.ai.framework.exception.ClientException;
import com.hh.ai.framework.exception.ServiceException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AccessDeniedException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * 应用版本快照：确定性 tar.gz 打包 / 安全解包 / 目录树哈希。
 *
 * <p>快照排除内部目录与文件（任意路径段）：{@code node_modules}、{@code .vite}、{@code dist}、
 * {@code .git}、{@code coverage}、{@code .turbo}、{@code .next}、{@code .notes.json}、{@code .DS_Store}；
 * 仅打包普通文件与目录，跳过符号链接/设备等特殊文件。</p>
 *
 * <p>树哈希算法：对排除后的普通文件按相对路径（{@code /} 分隔）字典序排序；每个文件计算
 * {@code SHA-256(relativePath UTF-8 || 0x00 || fileBytes)} 得 hex；再按序拼接
 * {@code relativePath + ":" + fileHex + "\n"}（UTF-8）计算 SHA-256，输出小写 hex。
 * 哈希与文件 mtime、遍历顺序无关。</p>
 *
 * <p>归档格式为 ustar（512 字节块、无 PAX 扩展），条目按相对路径字典序写入，文件模式 0644、
 * 目录 0755、mtime 归零，同名内容产生字节级一致的 tar.gz；路径超过 100 字节时使用 ustar prefix
 * 字段（总长不超过 255 字节）。</p>
 */
@Slf4j
@Component
public class AppSnapshotSupport {

    /** 任意路径段命中即排除的目录/文件名。 */
    public static final Set<String> EXCLUDED_SEGMENTS = Set.of(
            "node_modules", ".vite", "dist", ".git", "coverage", ".turbo", ".next", ".notes.json", ".DS_Store",
            ".hh-screenshots");

    private static final int BLOCK_SIZE = 512;
    private static final int NAME_FIELD_LENGTH = 100;
    private static final int PREFIX_FIELD_LENGTH = 155;
    private static final long MAX_TAR_FILE_SIZE = 077777777777L;
    private static final char TYPE_FILE = '0';
    private static final char TYPE_DIR = '5';
    private static final int IO_BUFFER_SIZE = 8192;
    private static final String EMPTY_TREE_HASH =
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";
    private static final TreeStats EMPTY_TREE_STATS = new TreeStats(EMPTY_TREE_HASH, 0, 0L);

    /**
     * 判断相对路径是否应排除。
     *
     * @param relativePath 相对路径（{@code /} 或 {@code \} 分隔均可）
     * @return 任一非空路径段为排除目录/文件名时返回 true
     */
    public boolean isExcluded(String relativePath) {
        if (relativePath == null || relativePath.isBlank()) {
            return false;
        }
        String normalized = relativePath.replace('\\', '/');
        for (String segment : normalized.split("/")) {
            if (segment.isEmpty() || ".".equals(segment)) {
                continue;
            }
            if (EXCLUDED_SEGMENTS.contains(segment)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 计算应用目录树的哈希与统计（不写入任何文件）。
     *
     * <p>目录不存在或不是目录时按"空树"处理，返回空树统计（哈希为 SHA-256 空串、
     * 文件数/字节数为 0），便于调用方在应用根缺失时走快照恢复流程；需要严格报错的打包入口
     * 见 {@link #createSnapshot(Path, Path)}。</p>
     *
     * @param appRoot 应用根目录
     * @return 树统计；目录缺失/非目录时为空树统计
     */
    public TreeStats computeTreeStats(Path appRoot) {
        if (appRoot == null) {
            return EMPTY_TREE_STATS;
        }
        Path root = appRoot.toAbsolutePath().normalize();
        if (!Files.isDirectory(root)) {
            return EMPTY_TREE_STATS;
        }
        List<FileEntry> files = collectFiles(root);
        MessageDigest treeDigest = sha256();
        long sizeBytes = 0L;
        try {
            for (FileEntry entry : files) {
                MessageDigest fileDigest = sha256();
                fileDigest.update(entry.relativePath().getBytes(StandardCharsets.UTF_8));
                fileDigest.update((byte) 0);
                try (InputStream in = Files.newInputStream(entry.path())) {
                    byte[] buffer = new byte[IO_BUFFER_SIZE];
                    int read;
                    while ((read = in.read(buffer)) != -1) {
                        fileDigest.update(buffer, 0, read);
                        sizeBytes += read;
                    }
                }
                String fileHex = HexFormat.of().formatHex(fileDigest.digest());
                treeDigest.update((entry.relativePath() + ":" + fileHex + "\n").getBytes(StandardCharsets.UTF_8));
            }
        } catch (IOException ex) {
            log.warn("Failed to read app files for tree stats: {}", ex.getMessage());
            throw new ServiceException("读取应用文件失败", ex, BaseErrorCode.SERVICE_ERROR);
        }
        return new TreeStats(HexFormat.of().formatHex(treeDigest.digest()), files.size(), sizeBytes);
    }

    /**
     * 创建确定性 tar.gz 版本快照（自动创建 snapshotFile 父目录；先写临时文件再原子替换）。
     *
     * @param appRoot      应用根目录（必须存在）
     * @param snapshotFile 快照输出文件路径
     * @return 快照结果（含树哈希、文件数、字节数、归档大小）
     * @throws ClientException  应用目录不存在或路径非法时
     * @throws ServiceException 打包/写入失败时
     */
    public SnapshotResult createSnapshot(Path appRoot, Path snapshotFile) {
        Path root = requireAppDirectory(appRoot);
        if (snapshotFile == null) {
            throw new ClientException("快照文件路径不能为空");
        }
        Path target = snapshotFile.toAbsolutePath().normalize();
        List<TreeEntry> entries = collectTreeEntries(root);
        Path parent = target.getParent();
        Path temp = null;
        try {
            if (parent != null) {
                Files.createDirectories(parent);
            }
            temp = Files.createTempFile(parent, ".hh-snapshot-", ".tmp");
            MessageDigest treeDigest = sha256();
            int fileCount = 0;
            long sizeBytes = 0L;
            try (OutputStream fileOut = Files.newOutputStream(temp);
                 GZIPOutputStream gzipOut = new GZIPOutputStream(fileOut, 64 * 1024);
                 BufferedOutputStream out = new BufferedOutputStream(gzipOut, 64 * 1024)) {
                for (TreeEntry entry : entries) {
                    if (entry.directory()) {
                        writeTarEntry(out, entry.relativePath() + "/", TYPE_DIR, null);
                        continue;
                    }
                    byte[] content = Files.readAllBytes(entry.path());
                    writeTarEntry(out, entry.relativePath(), TYPE_FILE, content);
                    MessageDigest fileDigest = sha256();
                    fileDigest.update(entry.relativePath().getBytes(StandardCharsets.UTF_8));
                    fileDigest.update((byte) 0);
                    fileDigest.update(content);
                    String fileHex = HexFormat.of().formatHex(fileDigest.digest());
                    treeDigest.update((entry.relativePath() + ":" + fileHex + "\n").getBytes(StandardCharsets.UTF_8));
                    fileCount++;
                    sizeBytes += content.length;
                }
                out.write(new byte[BLOCK_SIZE * 2]);
                out.flush();
            }
            Path archive = temp;
            temp = null;
            moveReplacing(archive, target);
            long archiveBytes = Files.size(target);
            return new SnapshotResult(HexFormat.of().formatHex(treeDigest.digest()), fileCount, sizeBytes, archiveBytes);
        } catch (ClientException ex) {
            deleteQuietly(temp);
            throw ex;
        } catch (IOException ex) {
            deleteQuietly(temp);
            log.warn("Failed to create app snapshot: {}", ex.getMessage());
            throw new ServiceException("保存版本快照失败", ex, BaseErrorCode.SERVICE_ERROR);
        }
    }

    /**
     * 安全解包版本快照到目标目录。
     *
     * <p>targetDir 不存在时自动创建；已存在时必须为空目录。解包拒绝绝对路径、{@code ..} 路径段、
     * 反斜杠/盘符、符号链接/硬链接等特殊条目以及排除路径。恢复后若 {@code expectedTreeHash}
     * 非空且与恢复目录的树哈希不一致，清理目标目录并抛 {@link ServiceException}。</p>
     *
     * @param snapshotFile     快照文件
     * @param expectedTreeHash 期望的树哈希；null/空白表示不校验
     * @param targetDir        恢复目标目录（不存在或为空）
     * @return 恢复后目录的树统计
     * @throws ClientException  目标目录非空/非法时
     * @throws ServiceException 快照损坏、含非法条目、校验失败时（目标目录会被清理）
     */
    public TreeStats restoreSnapshot(Path snapshotFile, String expectedTreeHash, Path targetDir) {
        if (snapshotFile == null || !Files.isRegularFile(snapshotFile)) {
            throw new ServiceException("版本快照不存在", BaseErrorCode.SERVICE_ERROR);
        }
        if (targetDir == null) {
            throw new ClientException("恢复目标目录不能为空");
        }
        Path target = targetDir.toAbsolutePath().normalize();
        boolean targetExisted = Files.exists(target, LinkOption.NOFOLLOW_LINKS);
        if (targetExisted) {
            if (!Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)) {
                throw new ClientException("恢复目标路径不是目录");
            }
            try (Stream<Path> children = Files.list(target)) {
                if (children.findAny().isPresent()) {
                    throw new ClientException("恢复目标目录必须为空");
                }
            } catch (IOException ex) {
                throw new ServiceException("恢复目标目录不可用", ex, BaseErrorCode.SERVICE_ERROR);
            }
        }
        try {
            if (!targetExisted) {
                Files.createDirectories(target);
            }
            try {
                extractTarGz(snapshotFile.toAbsolutePath().normalize(), target);
            } catch (IOException ex) {
                log.warn("Failed to extract app snapshot: {}", ex.getMessage());
                throw new ServiceException("版本快照文件损坏或格式非法", ex, BaseErrorCode.SERVICE_ERROR);
            }
            TreeStats stats = computeTreeStats(target);
            String expected = expectedTreeHash == null ? "" : expectedTreeHash.trim();
            if (!expected.isEmpty() && !expected.equalsIgnoreCase(stats.treeHash())) {
                log.warn("Restored snapshot tree hash mismatch: expected={}, actual={}", expected, stats.treeHash());
                cleanupTarget(target, targetExisted);
                throw new ServiceException("版本快照校验失败", BaseErrorCode.SERVICE_ERROR);
            }
            return stats;
        } catch (ServiceException | ClientException ex) {
            cleanupTarget(target, targetExisted);
            throw ex;
        } catch (IOException ex) {
            cleanupTarget(target, targetExisted);
            log.warn("Failed to restore app snapshot: {}", ex.getMessage());
            throw new ServiceException("恢复版本快照失败", ex, BaseErrorCode.SERVICE_ERROR);
        }
    }

    // ------------------------------------------------------------------
    // 目录遍历
    // ------------------------------------------------------------------

    private Path requireAppDirectory(Path appRoot) {
        if (appRoot == null) {
            throw new ClientException("应用目录不存在");
        }
        Path root = appRoot.toAbsolutePath().normalize();
        if (!Files.isDirectory(root)) {
            throw new ClientException("应用目录不存在");
        }
        return root;
    }

    private List<FileEntry> collectFiles(Path root) {
        List<FileEntry> files = new ArrayList<>();
        try {
            Files.walkFileTree(root, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    if (dir.equals(root)) {
                        return FileVisitResult.CONTINUE;
                    }
                    if (Files.isSymbolicLink(dir)) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    String relative = toRelativePath(root, dir);
                    if (isExcluded(relative)) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    String relative = toRelativePath(root, file);
                    if (isExcluded(relative)) {
                        return FileVisitResult.CONTINUE;
                    }
                    if (attrs.isRegularFile() && !attrs.isSymbolicLink()) {
                        files.add(new FileEntry(relative, file, attrs.size()));
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException ex) {
            log.warn("Failed to scan app directory: {}", ex.getMessage());
            throw new ServiceException("读取应用目录失败", ex, BaseErrorCode.SERVICE_ERROR);
        }
        files.sort(Comparator.comparing(FileEntry::relativePath));
        return files;
    }

    private List<TreeEntry> collectTreeEntries(Path root) {
        List<TreeEntry> entries = new ArrayList<>();
        try {
            Files.walkFileTree(root, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    if (dir.equals(root)) {
                        return FileVisitResult.CONTINUE;
                    }
                    if (Files.isSymbolicLink(dir)) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    String relative = toRelativePath(root, dir);
                    if (isExcluded(relative)) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                    entries.add(new TreeEntry(relative, dir, true));
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    String relative = toRelativePath(root, file);
                    if (isExcluded(relative)) {
                        return FileVisitResult.CONTINUE;
                    }
                    if (attrs.isRegularFile() && !attrs.isSymbolicLink()) {
                        entries.add(new TreeEntry(relative, file, false));
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException ex) {
            log.warn("Failed to scan app directory: {}", ex.getMessage());
            throw new ServiceException("读取应用目录失败", ex, BaseErrorCode.SERVICE_ERROR);
        }
        entries.sort(Comparator.comparing(TreeEntry::relativePath));
        return entries;
    }

    private static String toRelativePath(Path root, Path path) {
        Path relative = root.relativize(path);
        StringBuilder builder = new StringBuilder();
        int count = relative.getNameCount();
        for (int i = 0; i < count; i++) {
            if (i > 0) {
                builder.append('/');
            }
            builder.append(relative.getName(i).toString());
        }
        return builder.toString();
    }

    // ------------------------------------------------------------------
    // tar 写入（ustar / 512 字节块）
    // ------------------------------------------------------------------

    /**
     * 写入单个 tar 条目（头 + 内容 + 512 对齐填充）。包级可见，便于测试构造恶意归档。
     *
     * @param out       输出流
     * @param entryName 条目名（相对路径；目录以 {@code /} 结尾）
     * @param typeFlag  tar typeflag（{@code '0'} 普通文件、{@code '5'} 目录）
     * @param data      内容（目录传 null）
     * @throws IOException 写入失败
     */
    static void writeTarEntry(OutputStream out, String entryName, char typeFlag, byte[] data) throws IOException {
        byte[] content = data == null ? new byte[0] : data;
        out.write(buildTarHeader(entryName, content.length, typeFlag));
        if (content.length > 0) {
            out.write(content);
            int padding = (BLOCK_SIZE - (content.length % BLOCK_SIZE)) % BLOCK_SIZE;
            if (padding > 0) {
                out.write(new byte[padding]);
            }
        }
    }

    /**
     * 构造 ustar 头（512 字节）。路径超过 100 字节时自动拆分 name/prefix。
     *
     * @param entryName 条目名
     * @param size      内容字节数
     * @param typeFlag  typeflag
     * @return 512 字节头
     */
    static byte[] buildTarHeader(String entryName, long size, char typeFlag) {
        if (entryName == null || entryName.isEmpty()) {
            throw new IllegalArgumentException("tar entry name must not be empty");
        }
        if (size < 0 || size > MAX_TAR_FILE_SIZE) {
            throw new ClientException("文件过大，无法保存快照");
        }
        byte[] fullName = entryName.getBytes(StandardCharsets.UTF_8);
        byte[] nameField;
        byte[] prefixField = new byte[0];
        if (fullName.length <= NAME_FIELD_LENGTH) {
            nameField = fullName;
        } else {
            int split = findPrefixSplit(fullName);
            if (split < 0) {
                throw new ClientException("文件路径过长，无法保存快照");
            }
            prefixField = Arrays.copyOfRange(fullName, 0, split);
            nameField = Arrays.copyOfRange(fullName, split + 1, fullName.length);
        }
        byte[] header = new byte[BLOCK_SIZE];
        System.arraycopy(nameField, 0, header, 0, nameField.length);
        writeOctal(header, 100, 8, typeFlag == TYPE_DIR ? 0755L : 0644L);
        writeOctal(header, 108, 8, 0L);
        writeOctal(header, 116, 8, 0L);
        writeOctal(header, 124, 12, size);
        writeOctal(header, 136, 12, 0L);
        Arrays.fill(header, 148, 156, (byte) ' ');
        header[156] = (byte) typeFlag;
        // linkname 157..256、uname 265..296、gname 297..328、devmajor/devminor 保持全 0
        header[257] = 'u';
        header[258] = 's';
        header[259] = 't';
        header[260] = 'a';
        header[261] = 'r';
        header[262] = 0;
        header[263] = '0';
        header[264] = '0';
        System.arraycopy(prefixField, 0, header, 345, prefixField.length);
        long checksum = 0L;
        for (byte b : header) {
            checksum += (b & 0xFF);
        }
        writeChecksum(header, checksum);
        return header;
    }

    private static void writeChecksum(byte[] header, long checksum) {
        String octal = Long.toOctalString(checksum);
        if (octal.length() > 6) {
            throw new ClientException("文件路径过长，无法保存快照");
        }
        Arrays.fill(header, 148, 154, (byte) '0');
        int start = 154 - octal.length();
        for (int i = 0; i < octal.length(); i++) {
            header[start + i] = (byte) octal.charAt(i);
        }
        header[154] = 0;
        header[155] = ' ';
    }

    private static int findPrefixSplit(byte[] nameBytes) {
        int length = nameBytes.length;
        int upper = Math.min(PREFIX_FIELD_LENGTH, length - 1);
        for (int i = upper; i >= 1; i--) {
            if (nameBytes[i] == '/') {
                int suffixLength = length - i - 1;
                if (suffixLength >= 1 && suffixLength <= NAME_FIELD_LENGTH) {
                    return i;
                }
            }
        }
        return -1;
    }

    private static void writeOctal(byte[] header, int offset, int length, long value) {
        int digits = length - 1;
        String octal = Long.toOctalString(value);
        if (octal.length() > digits) {
            throw new IllegalArgumentException("tar numeric field overflow");
        }
        int padding = digits - octal.length();
        for (int i = 0; i < digits; i++) {
            header[offset + i] = (byte) (i < padding ? '0' : octal.charAt(i - padding));
        }
        header[offset + digits] = 0;
    }

    // ------------------------------------------------------------------
    // tar 读取（严格校验）
    // ------------------------------------------------------------------

    private void extractTarGz(Path archive, Path target) throws IOException {
        try (InputStream fileIn = Files.newInputStream(archive);
             GZIPInputStream gzipIn = new GZIPInputStream(fileIn, 64 * 1024);
             BufferedInputStream in = new BufferedInputStream(gzipIn, 64 * 1024)) {
            byte[] header = new byte[BLOCK_SIZE];
            while (true) {
                int read = readFully(in, header, 0, BLOCK_SIZE);
                if (read == 0) {
                    break;
                }
                if (read < BLOCK_SIZE) {
                    log.warn("Truncated tar header: {} bytes", read);
                    throw archiveCorrupt();
                }
                if (isAllZero(header)) {
                    int next = readFully(in, header, 0, BLOCK_SIZE);
                    if (next > 0 && (next < BLOCK_SIZE || !isAllZero(header))) {
                        log.warn("Invalid tar end-of-archive block");
                        throw archiveCorrupt();
                    }
                    break;
                }
                extractEntry(header, in, target);
            }
        }
    }

    private void extractEntry(byte[] header, InputStream in, Path target) throws IOException {
        long storedChecksum = parseOctal(header, 148, 8);
        long unsignedSum = 0L;
        long signedSum = 0L;
        for (int i = 0; i < BLOCK_SIZE; i++) {
            if (i >= 148 && i < 156) {
                unsignedSum += ' ';
                signedSum += ' ';
            } else {
                unsignedSum += header[i] & 0xFF;
                signedSum += header[i];
            }
        }
        if (storedChecksum != unsignedSum && storedChecksum != signedSum) {
            log.warn("Tar checksum mismatch: stored={}, unsigned={}", storedChecksum, unsignedSum);
            throw archiveCorrupt();
        }
        long size = parseOctal(header, 124, 12);
        char typeFlag = (char) (header[156] & 0xFF);
        String name = parseString(header, 0, NAME_FIELD_LENGTH);
        if (isUstar(header)) {
            String prefix = parseString(header, 345, PREFIX_FIELD_LENGTH);
            if (!prefix.isEmpty()) {
                name = prefix + "/" + name;
            }
        }
        boolean directoryEntry = typeFlag == TYPE_DIR;
        boolean regularFileEntry = typeFlag == TYPE_FILE || typeFlag == 0;
        if (!directoryEntry && !regularFileEntry) {
            log.warn("Unsupported tar entry type '{}' for entry", typeFlag);
            throw new ServiceException("版本快照包含不支持的条目类型", BaseErrorCode.SERVICE_ERROR);
        }
        if (directoryEntry) {
            if (size != 0) {
                log.warn("Directory tar entry with non-zero size: {}", size);
                throw archiveCorrupt();
            }
            String normalized = normalizeArchivePath(name, true, target);
            Files.createDirectories(target.resolve(normalized));
            return;
        }
        if (size < 0 || size > MAX_TAR_FILE_SIZE) {
            log.warn("Tar entry size out of range: {}", size);
            throw archiveCorrupt();
        }
        String normalized = normalizeArchivePath(name, false, target);
        Path file = target.resolve(normalized).normalize();
        if (Files.isDirectory(file, LinkOption.NOFOLLOW_LINKS)) {
            log.warn("Tar file entry conflicts with directory: {}", normalized);
            throw archiveCorrupt();
        }
        Path parent = file.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        try (OutputStream out = Files.newOutputStream(file,
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
            byte[] buffer = new byte[IO_BUFFER_SIZE];
            long remaining = size;
            while (remaining > 0) {
                int want = (int) Math.min(buffer.length, remaining);
                int read = in.read(buffer, 0, want);
                if (read < 0) {
                    log.warn("Truncated tar file data for entry");
                    throw archiveCorrupt();
                }
                out.write(buffer, 0, read);
                remaining -= read;
            }
        }
        int padding = (int) ((BLOCK_SIZE - (size % BLOCK_SIZE)) % BLOCK_SIZE);
        if (padding > 0) {
            skipFully(in, padding);
        }
    }

    private String normalizeArchivePath(String rawName, boolean directory, Path target) {
        if (rawName == null || rawName.isEmpty() || rawName.indexOf('\0') >= 0) {
            throw invalidArchivePath();
        }
        String name = rawName;
        if (directory && name.endsWith("/")) {
            name = name.substring(0, name.length() - 1);
        }
        if (name.isEmpty() || name.startsWith("/") || name.indexOf('\\') >= 0 || name.indexOf(':') >= 0) {
            throw invalidArchivePath();
        }
        String[] segments = name.split("/", -1);
        for (String segment : segments) {
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)) {
                throw invalidArchivePath();
            }
            if (segment.endsWith(".") || segment.endsWith(" ")) {
                throw invalidArchivePath();
            }
            for (int i = 0; i < segment.length(); i++) {
                char c = segment.charAt(i);
                if (c < 0x20 || c == '<' || c == '>' || c == '"' || c == '|' || c == '?' || c == '*') {
                    throw invalidArchivePath();
                }
            }
        }
        if (isExcluded(name)) {
            throw invalidArchivePath();
        }
        Path resolved = target.resolve(name).normalize();
        if (!resolved.startsWith(target) || resolved.equals(target)) {
            throw invalidArchivePath();
        }
        return name;
    }

    private static ServiceException invalidArchivePath() {
        return new ServiceException("版本快照包含非法路径", BaseErrorCode.SERVICE_ERROR);
    }

    private static ServiceException archiveCorrupt() {
        return new ServiceException("版本快照文件损坏或格式非法", BaseErrorCode.SERVICE_ERROR);
    }

    private static long parseOctal(byte[] header, int offset, int length) {
        int end = offset + length;
        int i = offset;
        while (i < end && (header[i] == 0 || header[i] == ' ')) {
            i++;
        }
        long value = 0L;
        boolean terminated = false;
        for (; i < end; i++) {
            byte b = header[i];
            if (b == 0 || b == ' ') {
                terminated = true;
                continue;
            }
            if (terminated || b < '0' || b > '7') {
                throw archiveCorrupt();
            }
            value = (value << 3) + (b - '0');
            if (value > MAX_TAR_FILE_SIZE) {
                throw archiveCorrupt();
            }
        }
        return value;
    }

    private static String parseString(byte[] header, int offset, int length) {
        int end = offset;
        int limit = offset + length;
        while (end < limit && header[end] != 0) {
            end++;
        }
        return new String(header, offset, end - offset, StandardCharsets.UTF_8);
    }

    private static boolean isUstar(byte[] header) {
        return header[257] == 'u' && header[258] == 's' && header[259] == 't'
                && header[260] == 'a' && header[261] == 'r' && header[262] == 0;
    }

    private static boolean isAllZero(byte[] block) {
        for (byte b : block) {
            if (b != 0) {
                return false;
            }
        }
        return true;
    }

    private static int readFully(InputStream in, byte[] buffer, int offset, int length) throws IOException {
        int total = 0;
        while (total < length) {
            int read = in.read(buffer, offset + total, length - total);
            if (read < 0) {
                break;
            }
            total += read;
        }
        return total;
    }

    private static void skipFully(InputStream in, int bytes) throws IOException {
        int remaining = bytes;
        byte[] scratch = new byte[Math.min(bytes, 64)];
        while (remaining > 0) {
            int read = in.read(scratch, 0, Math.min(scratch.length, remaining));
            if (read < 0) {
                throw archiveCorrupt();
            }
            remaining -= read;
        }
    }

    // ------------------------------------------------------------------
    // 辅助
    // ------------------------------------------------------------------

    private static void moveReplacing(Path source, Path target) throws IOException {
        try {
            Files.move(source, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException | FileAlreadyExistsException | AccessDeniedException ex) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private void cleanupTarget(Path target, boolean targetExisted) {
        if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(target)) {
            List<Path> paths = walk.sorted(Comparator.reverseOrder()).toList();
            for (Path path : paths) {
                if (path.equals(target) && targetExisted) {
                    continue;
                }
                Files.deleteIfExists(path);
            }
        } catch (IOException ex) {
            log.warn("Failed to clean restore target directory: {}", ex.getMessage());
        }
    }

    private static void deleteQuietly(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException ignored) {
            // best effort
        }
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 not available", ex);
        }
    }

    private record FileEntry(String relativePath, Path path, long size) {
    }

    private record TreeEntry(String relativePath, Path path, boolean directory) {
    }
}
