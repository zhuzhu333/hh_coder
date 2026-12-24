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
package com.hh.ai.app.concurrent;

import org.springframework.stereotype.Component;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Per-application mutual exclusion lock shared by run execution and version activation.
 *
 * <p>Runs and version switches for the same application must never interleave file mutations.
 * The database also enforces at most one active run per room; this lock protects the
 * version-restore / switch / runtime-sync critical sections.
 */
@Component
public class AppLockRegistry {

    private final ConcurrentHashMap<String, ReentrantLock> locks = new ConcurrentHashMap<>();

    public ReentrantLock lockFor(String appId) {
        return locks.computeIfAbsent(appId, ignored -> new ReentrantLock());
    }

    public boolean tryLock(String appId, long timeoutMillis) {
        ReentrantLock lock = lockFor(appId);
        try {
            return lock.tryLock(timeoutMillis, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    public boolean tryLockNow(String appId) {
        return lockFor(appId).tryLock();
    }

    public void unlock(String appId) {
        ReentrantLock lock = locks.get(appId);
        if (lock != null && lock.isHeldByCurrentThread()) {
            lock.unlock();
        }
    }

    public boolean isLocked(String appId) {
        ReentrantLock lock = locks.get(appId);
        return lock != null && lock.isLocked();
    }
}
