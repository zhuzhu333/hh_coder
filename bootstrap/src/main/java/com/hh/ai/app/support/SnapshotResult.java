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

/**
 * 应用版本快照创建结果。
 *
 * @param treeHash    目录树哈希（与快照内容一致）
 * @param fileCount   参与快照的普通文件数量
 * @param sizeBytes   参与快照的普通文件字节总数
 * @param archiveBytes 生成的 tar.gz 归档字节数
 */
public record SnapshotResult(String treeHash, int fileCount, long sizeBytes, long archiveBytes) {

    /**
     * 转为树统计。
     *
     * @return {@link TreeStats}
     */
    public TreeStats toTreeStats() {
        return new TreeStats(treeHash, fileCount, sizeBytes);
    }

    /**
     * 转为树统计（{@link #toTreeStats()} 的别名，便于调用方表达）。
     *
     * @return {@link TreeStats}
     */
    public TreeStats stats() {
        return toTreeStats();
    }
}
