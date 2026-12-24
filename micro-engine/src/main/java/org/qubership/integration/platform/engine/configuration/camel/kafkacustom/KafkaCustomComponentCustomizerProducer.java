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

package org.qubership.integration.platform.engine.configuration.camel.kafkacustom;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Produces;
import jakarta.inject.Named;
import org.apache.camel.spi.ComponentCustomizer;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.qubership.integration.platform.engine.camel.components.kafka.KafkaCustomComponent;
import org.qubership.integration.platform.engine.camel.components.kafka.configuration.KafkaCustomConfiguration;

import java.util.Arrays;
import java.util.List;
import java.util.Optional;


@ApplicationScoped
public class KafkaCustomComponentCustomizerProducer {
    @ConfigProperty(name = "camel.component.kafka.ssl-truststore-location")
    String sslTruststoreLocation;

    @ConfigProperty(name = "camel.component.kafka.ssl-truststore-password")
    Optional<String> sslTruststorePassword;

    @ConfigProperty(name = "camel.component.kafka.ssl-truststore-type")
    String sslTruststoreType;

    @ConfigProperty(name = "cip.camel.component.kafka.legacy-header-names")
    Optional<String> legacyHeaderNames;

    @Produces
    @ApplicationScoped
    @Named("kafkaCustomComponentCustomizer")
    public ComponentCustomizer kafkaCustomComponentCustomizer() {
        return ComponentCustomizer.builder(KafkaCustomComponent.class)
            .build((component) -> {
                KafkaCustomConfiguration config = component.getConfiguration();

                // copy only necessary properties
                config.setSslTruststoreLocation(sslTruststoreLocation);
                config.setSslTruststorePassword(sslTruststorePassword.orElse(""));
                config.setSslTruststoreType(sslTruststoreType);
                config.setLegacyHeaderNames(legacyHeaderNames
                    .map(value -> Arrays.stream(value.split(","))
                        .map(String::trim)
                        .filter(name -> !name.isEmpty())
                        .toList())
                    .orElseGet(List::of));
            });
    }
}
