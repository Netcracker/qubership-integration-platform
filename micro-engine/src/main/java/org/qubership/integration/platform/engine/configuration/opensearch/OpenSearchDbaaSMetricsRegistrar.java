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

package org.qubership.integration.platform.engine.configuration.opensearch;

import com.netcracker.cloud.dbaas.client.entity.database.AbstractDatabase;
import com.netcracker.cloud.dbaas.client.entity.database.type.DatabaseType;
import com.netcracker.cloud.dbaas.client.metrics.DatabaseMetricProperties;
import com.netcracker.cloud.dbaas.client.metrics.DbaaSMetricsRegistrar;
import com.netcracker.cloud.dbaas.client.metrics.MetricsProvider;
import com.netcracker.cloud.dbaas.client.opensearch.entity.OpensearchDBType;
import com.netcracker.cloud.dbaas.client.opensearch.metrics.OpensearchMetricsProvider;
import io.quarkus.arc.All;
import jakarta.inject.Inject;
import jakarta.inject.Singleton;
import org.apache.hc.client5.http.impl.async.HttpAsyncClientBuilder;

import java.util.List;
import java.util.Map;

@Singleton
public class OpenSearchDbaaSMetricsRegistrar extends DbaaSMetricsRegistrar {

    @Inject
    public OpenSearchDbaaSMetricsRegistrar(@All List<MetricsProvider<? extends AbstractDatabase>> metricsProviders) {
        super(metricsProviders);
    }

    @Override
    public <T, D extends AbstractDatabase<T>> void registerMetrics(
            DatabaseType<T, D> databaseType,
            DatabaseMetricProperties metricProperties
    ) {
        if (OpensearchDBType.INSTANCE.getDatabaseClass().equals(databaseType.getDatabaseClass())) {
            Map<String, Object> extraParameters = metricProperties.getExtraParameters();
            if (extraParameters != null
                    && extraParameters.get(OpensearchMetricsProvider.HTTP_CLIENT_BUILDER) instanceof HttpAsyncClientBuilder httpClientBuilder) {
                httpClientBuilder.disableContentCompression();
            }
        }
        super.registerMetrics(databaseType, metricProperties);
    }
}
