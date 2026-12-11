/*
 * Copyright 2024-2025 NetCracker Technology Corporation
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.qubership.integration.platform.parsers.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ParsedSystemModelImpl implements ParsedSystemModel {

    private String description;
    private String version;
    private String rootSourceName;

    @Builder.Default
    private List<ParsedOperation> operations = new ArrayList<>();

    @Builder.Default
    private List<ParsedEnvironment> environments = new ArrayList<>();

    public ParsedSystemModelImpl(String description, String version, List<ParsedOperation> operations, List<ParsedEnvironment> environments) {
        this(description, version, null, operations, environments);
    }
}
