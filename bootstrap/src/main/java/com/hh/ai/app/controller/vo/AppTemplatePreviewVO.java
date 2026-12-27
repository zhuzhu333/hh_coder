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
package com.hh.ai.app.controller.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * Response of {@code GET /app-templates/{templateId}/preview} (ensure / read-only view).
 *
 * <p>{@code url} and {@code port} are {@code null} only when no preview row (and therefore no
 * persisted port) exists, e.g. the synthetic STOPPED response for an unvisited template or the
 * synthetic ERROR response when the template snapshot is missing. {@code lastError} and
 * {@code errorCode} are non-null only for {@code ERROR} — including the transient ERROR
 * returned by {@code refresh=false} (unhealthy container / stale STARTING) which is never
 * persisted.</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class AppTemplatePreviewVO {

    private String templateId;

    /** {@code STOPPED / STARTING / RUNNING / ERROR}. */
    private String status;

    /** Stable preview origin for the persisted port; {@code null} when no port is assigned. */
    private String url;

    private Integer port;

    /** Readable, sanitized error; only non-null when {@code status=ERROR}. */
    private String lastError;

    /** {@code A020012 / A020013 / B020001 / B020005}; only non-null when {@code status=ERROR}. */
    private String errorCode;
}
