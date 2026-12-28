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

package org.qubership.integration.platform.parsers;

/** A source with its path relative to the API source directory, including subdirectories used by references. */
public class SpecificationSource {

    private final String name;
    private final String source;
    private final boolean mainSource;

    public SpecificationSource(String name, String source) {
        this(name, source, false);
    }

    public SpecificationSource(String name, String source, boolean mainSource) {
        this.name = name;
        this.source = source;
        this.mainSource = mainSource;
    }

    public String getName() {
        return name;
    }

    public String getSource() {
        return source;
    }

    public boolean isMainSource() {
        return mainSource;
    }
}
