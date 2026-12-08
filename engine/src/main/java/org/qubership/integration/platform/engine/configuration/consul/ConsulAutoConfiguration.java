package org.qubership.integration.platform.engine.configuration.consul;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@AutoConfiguration
@EnableConfigurationProperties(ConsulKeysProperties.class)
public class ConsulAutoConfiguration {
}
