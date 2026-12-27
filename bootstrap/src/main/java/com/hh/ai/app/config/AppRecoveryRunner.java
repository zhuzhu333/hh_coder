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
package com.hh.ai.app.config;

import com.hh.ai.app.service.AppPreviewService;
import com.hh.ai.app.service.AppRunCoordinator;
import com.hh.ai.app.service.AppTemplatePreviewService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * Restart recovery for App Studio, executed after the schema migration.
 *
 * <ol>
 *   <li>Non-terminal runs left over from the previous process are marked FAILED
 *       ({@code SERVER_RESTARTED}) and their application roots restored to the active
 *       version, so an app can never stay stuck in RUNNING.</li>
 *   <li>Persisted preview rows are reconciled against real Docker container state and
 *       orphaned managed containers are removed.</li>
 *   <li>Template preview rows/containers/workspaces are reconciled independently of the
 *       application previews (never touches {@code hh-app-*} or user workspaces).</li>
 * </ol>
 */
@Slf4j
@Component
@RequiredArgsConstructor
@Order(10)
public class AppRecoveryRunner implements ApplicationRunner, Ordered {

    private final AppRunCoordinator runCoordinator;
    private final AppPreviewService previewService;
    private final AppTemplatePreviewService templatePreviewService;

    @Override
    public void run(ApplicationArguments args) {
        try {
            runCoordinator.recoverInterruptedRuns();
        } catch (RuntimeException ex) {
            log.warn("App run restart recovery failed", ex);
        }
        try {
            previewService.reconcileOnStartup();
        } catch (RuntimeException ex) {
            log.warn("App preview restart reconciliation failed", ex);
        }
        try {
            templatePreviewService.reconcileOnStartup();
        } catch (RuntimeException ex) {
            log.warn("Template preview restart reconciliation failed", ex);
        }
    }

    @Override
    public int getOrder() {
        return 10;
    }
}
