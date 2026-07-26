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

import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.harness.agent.filesystem.AbstractFilesystem;
import io.agentscope.harness.agent.filesystem.model.EditResult;
import io.agentscope.harness.agent.filesystem.model.ExecuteResponse;
import io.agentscope.harness.agent.filesystem.model.FileUploadResponse;
import io.agentscope.harness.agent.filesystem.model.WriteResult;
import io.agentscope.harness.agent.filesystem.sandbox.SandboxBackedFilesystem;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public class SafeSandboxBackedFilesystem extends SandboxBackedFilesystem {

    private static final int BASE64_CHUNK_SIZE = 8_000;
    private static final int DEFAULT_WRITE_TIMEOUT_SECONDS = 60;

    @Override
    public ExecuteResponse execute(RuntimeContext context, String command, Integer timeoutSeconds) {
        String encoded = base64(command == null ? "" : command);
        String tempPath = "/tmp/hh-exec-" + UUID.randomUUID() + ".sh";
        String safeCommand = "tmp=" + tempPath
                + "; printf %s " + encoded
                + " | base64 -d > $tmp; sh $tmp; status=$?; rm -f $tmp; exit $status";
        return super.execute(context, safeCommand, timeoutSeconds);
    }

    @Override
    public WriteResult write(RuntimeContext context, String path, String content) {
        return writeContent(context, path, content, false);
    }

    @Override
    public EditResult edit(RuntimeContext context, String path, String oldString, String newString, boolean replaceAll) {
        AbstractFilesystem.validatePath(path);
        String current = readWholeFile(context, path);
        if (current == null) {
            return EditResult.fail("Error: File '" + path + "' not found");
        }
        int occurrences = countOccurrences(current, oldString);
        if (occurrences == 0) {
            return EditResult.fail("Error: String not found in file: '" + path + "'");
        }
        if (occurrences > 1 && !replaceAll) {
            return EditResult.fail(
                    "Error: String '" + oldString + "' appears multiple times. Use replaceAll=true to replace all occurrences.");
        }
        String updated = replaceAll
                ? current.replace(oldString, newString)
                : current.replaceFirst(java.util.regex.Pattern.quote(oldString),
                        java.util.regex.Matcher.quoteReplacement(newString));
        WriteResult writeResult = writeContent(context, path, updated, true);
        if (!writeResult.isSuccess()) {
            return EditResult.fail("Error editing file '" + path + "': " + writeResult.error());
        }
        return EditResult.ok(path, occurrences);
    }

    private WriteResult writeContent(RuntimeContext context, String path, String content, boolean overwrite) {
        AbstractFilesystem.validatePath(path);
        ExecuteResponse preflight = execute(context, preflightCommand(path, overwrite), DEFAULT_WRITE_TIMEOUT_SECONDS);
        if (!preflight.isSuccess()) {
            if (preflight.output() != null && preflight.output().contains("EXISTS")) {
                return WriteResult.fail("Cannot write to " + path
                        + " because it already exists. Read and then make an edit, or write to a new path.");
            }
            return WriteResult.fail("Failed to write file '" + path + "': " + safeOutput(preflight));
        }

        String pathBase64 = base64(path);
        String contentBase64 = base64(content == null ? "" : content);
        String tempPath = "/tmp/hh-upload-" + UUID.randomUUID() + ".b64";
        ExecuteResponse init = execute(context, "tmp=" + tempPath + "; : > $tmp", DEFAULT_WRITE_TIMEOUT_SECONDS);
        if (!init.isSuccess()) {
            return WriteResult.fail("Failed to write file '" + path + "': " + safeOutput(init));
        }

        for (int offset = 0; offset < contentBase64.length(); offset += BASE64_CHUNK_SIZE) {
            String chunk = contentBase64.substring(offset, Math.min(offset + BASE64_CHUNK_SIZE, contentBase64.length()));
            ExecuteResponse append = execute(context, "tmp=" + tempPath + "; printf %s " + chunk + " >> $tmp",
                    DEFAULT_WRITE_TIMEOUT_SECONDS);
            if (!append.isSuccess()) {
                cleanup(context, tempPath);
                return WriteResult.fail("Failed to write file '" + path + "': " + safeOutput(append));
            }
        }

        ExecuteResponse decode = execute(context,
                "tmp=" + tempPath + "; path=$(printf %s " + pathBase64
                        + " | base64 -d); base64 -d $tmp > $path; status=$?; rm -f $tmp; exit $status",
                DEFAULT_WRITE_TIMEOUT_SECONDS);
        if (!decode.isSuccess()) {
            return WriteResult.fail("Failed to write file '" + path + "': " + safeOutput(decode));
        }
        return WriteResult.ok(path);
    }

    @Override
    public List<FileUploadResponse> uploadFiles(RuntimeContext context, List<Map.Entry<String, byte[]>> files) {
        List<FileUploadResponse> responses = new ArrayList<>();
        if (files == null) {
            return responses;
        }
        for (Map.Entry<String, byte[]> file : files) {
            String content = new String(file.getValue() == null ? new byte[0] : file.getValue(), StandardCharsets.UTF_8);
            WriteResult result = write(context, file.getKey(), content);
            if (result.isSuccess()) {
                responses.add(FileUploadResponse.success(file.getKey()));
            } else {
                responses.add(FileUploadResponse.fail(file.getKey(), result.error()));
            }
        }
        return responses;
    }

    private String preflightCommand(String path, boolean overwrite) {
        String pathBase64 = base64(path);
        String existsCheck = overwrite ? "" : "if [ -e $path ]; then echo EXISTS; exit 1; fi; ";
        return "path=$(printf %s " + pathBase64
                + " | base64 -d); " + existsCheck + "mkdir -p $(dirname $path) 2>&1";
    }

    private String base64(String value) {
        return Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private String readWholeFile(RuntimeContext context, String path) {
        String pathBase64 = base64(path);
        ExecuteResponse response = execute(context,
                "path=$(printf %s " + pathBase64
                        + " | base64 -d); if [ ! -f $path ]; then echo __HH_NOT_FOUND__; else base64 $path; fi",
                DEFAULT_WRITE_TIMEOUT_SECONDS);
        if (!response.isSuccess() || response.output() == null) {
            return null;
        }
        String output = response.output().strip();
        if ("__HH_NOT_FOUND__".equals(output)) {
            return null;
        }
        byte[] bytes = Base64.getMimeDecoder().decode(output);
        return new String(bytes, StandardCharsets.UTF_8);
    }

    private int countOccurrences(String text, String needle) {
        if (text == null || needle == null || needle.isEmpty()) {
            return 0;
        }
        int count = 0;
        int index = 0;
        while ((index = text.indexOf(needle, index)) >= 0) {
            count++;
            index += needle.length();
        }
        return count;
    }

    private void cleanup(RuntimeContext context, String tempPath) {
        execute(context, "rm -f " + tempPath, DEFAULT_WRITE_TIMEOUT_SECONDS);
    }

    private String safeOutput(ExecuteResponse response) {
        if (response == null || response.output() == null || response.output().isBlank()) {
            return "exitCode=" + (response == null ? "unknown" : response.exitCode());
        }
        return response.output().strip();
    }
}
