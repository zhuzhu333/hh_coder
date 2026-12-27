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
 * 应用目录树统计与摘要。
 *
 * @param treeHash  目录树哈希（64 位小写十六进制 SHA-256）
 * @param fileCount 参与哈希的普通文件数量（排除内部目录/文件）
 * @param sizeBytes 参与哈希的普通文件字节总数
 */
public record TreeStats(String treeHash, int fileCount, long sizeBytes) {
}
