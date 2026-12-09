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

package org.qubership.integration.platform.camelk.model;

import lombok.Getter;
import org.qubership.integration.platform.camelk.sources.IntegrationServiceCatalog;

import java.util.*;
import java.util.function.Function;

@Getter
public class ResourceBuildContext<T> {
    private final BuildInfo buildInfo;
    private final Map<String, Object> buildCache;
    private final IntegrationServiceCatalog serviceCatalog;
    private final Function<String, String> routeVariableLookup;
    private final T data;

    /**
     * {@code serviceCatalog} is required, not defaulted. A single-argument overload of this
     * method used to fall back to an always-empty catalog, so a caller that forgot to pass one
     * compiled fine and only failed at deploy time, with every {@code service-call} element
     * unable to resolve its external system. Pass the real catalog bean in production code, and
     * a mock in tests that do not care about system resolution.
     */
    public static ResourceBuildContext<Void> create(BuildInfo buildInfo, IntegrationServiceCatalog serviceCatalog) {
        return create(buildInfo, serviceCatalog, null);
    }

    /**
     * Creates a build context with a lookup for design-time variables in egress destinations.
     *
     * @param routeVariableLookup lookup that receives the name inside the reference, including any Secret qualifier.
     *                            A lookup result of {@code null} marks a name as unresolved. Pass {@code null}
     *                            to skip variable substitution.
     */
    public static ResourceBuildContext<Void> create(
            BuildInfo buildInfo,
            IntegrationServiceCatalog serviceCatalog,
            Function<String, String> routeVariableLookup
    ) {
        return new ResourceBuildContext<>(buildInfo, new HashMap<>(), serviceCatalog, routeVariableLookup, null);
    }

    public <U> ResourceBuildContext<U> updateTo(U data) {
        return new ResourceBuildContext<>(buildInfo, buildCache, serviceCatalog, routeVariableLookup, data);
    }

    private ResourceBuildContext(
            BuildInfo buildInfo,
            Map<String, Object> buildCache,
            IntegrationServiceCatalog serviceCatalog,
            Function<String, String> routeVariableLookup,
            T data
    ) {
        this.buildInfo = buildInfo;
        this.buildCache = buildCache;
        this.serviceCatalog = serviceCatalog;
        this.routeVariableLookup = routeVariableLookup;
        this.data = data;
    }
}
