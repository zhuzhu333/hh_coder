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

import com.hh.ai.app.config.AppProperties;
import com.hh.ai.app.dao.entity.AppPreviewDO;
import com.hh.ai.app.dao.entity.AppTemplatePreviewDO;
import com.hh.ai.app.dao.mapper.AppPreviewMapper;
import com.hh.ai.app.dao.mapper.AppTemplatePreviewMapper;
import com.hh.ai.app.enums.AppErrorCode;
import com.hh.ai.app.runtime.AppRuntimeClient;
import com.hh.ai.framework.exception.ServiceException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Shared host-port allocator for application previews ({@code t_app_preview}) and template
 * previews ({@code t_app_template_preview}).
 *
 * <p>Both preview kinds draw from the same configured range ({@code hh.app.preview-port-min} ..
 * {@code hh.app.preview-port-max}) and must never collide. Allocation is serialized with a
 * process-wide lock and considers three sources of "already used" ports:</p>
 * <ol>
 *   <li>persisted rows in both preview tables,</li>
 *   <li>in-process reservations ({@code reserved}) held between allocation and the moment the
 *       caller persists the port,</li>
 *   <li>the operating system ({@link AppRuntimeClient#isPortFree(int)}).</li>
 * </ol>
 *
 * <p>Application previews scan from the bottom of the range upwards, template previews scan
 * from the top downwards, which keeps the two kinds apart and reduces accidental origin reuse
 * while still sharing one pool. The caller must call {@link #release(int)} once the port has
 * been persisted (or when persisting failed); never allocate/release inside a database
 * transaction, because the port only becomes visible to other allocators after commit.</p>
 */
@Component
@RequiredArgsConstructor
public class AppPreviewPortAllocator {

    private final AppPreviewMapper appPreviewMapper;
    private final AppTemplatePreviewMapper templatePreviewMapper;
    private final AppRuntimeClient runtime;
    private final AppProperties properties;

    private final ReentrantLock lock = new ReentrantLock();
    private final Set<Integer> reserved = ConcurrentHashMap.newKeySet();

    /**
     * Allocates a port for an application preview, scanning from {@code previewPortMin} upwards.
     *
     * @return an unused host port, reserved until {@link #release(int)} is called
     */
    public int allocateForApp() {
        return allocate(true);
    }

    /**
     * Allocates a port for a template preview, scanning from {@code previewPortMax} downwards.
     *
     * @return an unused host port, reserved until {@link #release(int)} is called
     */
    public int allocateForTemplate() {
        return allocate(false);
    }

    /**
     * Releases an in-process reservation after the port has been persisted in a preview row (or
     * persisting failed). The port then remains "used" through the persisted rows.
     *
     * @param port previously allocated port
     */
    public void release(int port) {
        reserved.remove(port);
    }

    private int allocate(boolean ascending) {
        lock.lock();
        try {
            Set<Integer> used = new HashSet<>(reserved);
            List<AppPreviewDO> appPreviews = appPreviewMapper.selectList(null);
            if (appPreviews != null) {
                for (AppPreviewDO preview : appPreviews) {
                    if (preview != null && preview.getHostPort() != null) {
                        used.add(preview.getHostPort());
                    }
                }
            }
            List<AppTemplatePreviewDO> templatePreviews = templatePreviewMapper.selectList(null);
            if (templatePreviews != null) {
                for (AppTemplatePreviewDO preview : templatePreviews) {
                    if (preview != null && preview.getHostPort() != null) {
                        used.add(preview.getHostPort());
                    }
                }
            }
            int min = Math.max(1, properties.getPreviewPortMin());
            int max = Math.max(min, properties.getPreviewPortMax());
            for (int i = 0; i <= max - min; i++) {
                int port = ascending ? min + i : max - i;
                if (used.contains(port)) {
                    continue;
                }
                if (runtime.isPortFree(port)) {
                    reserved.add(port);
                    return port;
                }
            }
            throw new ServiceException("没有可用的预览端口（范围 " + min + "-" + max + "），请检查端口占用或配置",
                    AppErrorCode.APP_RUNTIME_UNAVAILABLE);
        } finally {
            lock.unlock();
        }
    }
}
