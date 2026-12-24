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

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.springframework.util.StreamUtils;

import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.Statement;

/**
 * Applies the idempotent App Studio schema migration at backend startup.
 *
 * <p>Existing data volumes (created before M1) are upgraded automatically; fresh volumes
 * already receive the tables from {@code docker/postgres/init/01-schema.sql} and this runner
 * is a no-op for them. Runs before the restart-recovery runner ({@code @Order(0)}).
 */
@Slf4j
@Component
@RequiredArgsConstructor
@Order(0)
public class AppSchemaInitializer implements ApplicationRunner, Ordered {

    private static final String MIGRATION_SCRIPT = "sql/2026-12-24-app-studio.sql";

    private final DataSource dataSource;

    @Override
    public void run(ApplicationArguments args) {
        try {
            ClassPathResource resource = new ClassPathResource(MIGRATION_SCRIPT);
            String sql = StreamUtils.copyToString(resource.getInputStream(), StandardCharsets.UTF_8);
            try (Connection connection = dataSource.getConnection(); Statement statement = connection.createStatement()) {
                statement.execute(sql);
            }
            log.info("App Studio schema migration applied. script={}", MIGRATION_SCRIPT);
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to apply App Studio schema migration: " + MIGRATION_SCRIPT, ex);
        }
    }

    @Override
    public int getOrder() {
        return 0;
    }
}
