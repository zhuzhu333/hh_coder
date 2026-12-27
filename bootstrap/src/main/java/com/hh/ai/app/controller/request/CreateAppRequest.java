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
package com.hh.ai.app.controller.request;

import lombok.Data;

@Data
public class CreateAppRequest {

    /** Optional display name; derived from the prompt when blank. */
    private String name;

    /** Optional first requirement; when present the first run is submitted immediately. */
    private String prompt;

    /** Optional built-in starter template id; M1 only supports {@code vite-react-ts}. */
    private String template;

    /** Optional user-saved application template id; takes precedence over {@link #template}. */
    private String templateId;
}
