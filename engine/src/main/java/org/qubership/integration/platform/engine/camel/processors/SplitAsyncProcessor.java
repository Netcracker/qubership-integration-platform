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

package org.qubership.integration.platform.engine.camel.processors;

import org.apache.camel.Exchange;
import org.apache.camel.Processor;
import org.qubership.integration.platform.engine.model.constants.CamelConstants.Properties;
import org.qubership.integration.platform.engine.model.deployment.properties.CamelDebuggerProperties;
import org.qubership.integration.platform.engine.service.debugger.CamelDebugger;
import org.qubership.integration.platform.engine.service.debugger.CamelDebuggerPropertiesService;
import org.qubership.integration.platform.engine.service.debugger.logging.AbstractChainLogger;
import org.qubership.integration.platform.engine.service.debugger.util.SplitAsyncBranch;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicInteger;

@Component
public class SplitAsyncProcessor implements Processor {

    private final CamelDebuggerPropertiesService propertiesService;
    private final AbstractChainLogger chainLogger;

    public SplitAsyncProcessor() {
        this(null, null);
    }

    @Autowired
    public SplitAsyncProcessor(
            CamelDebuggerPropertiesService propertiesService,
            AbstractChainLogger chainLogger
    ) {
        this.propertiesService = propertiesService;
        this.chainLogger = chainLogger;
    }

    @Override
    public void process(Exchange exchange) throws Exception {
        exchange.setProperty(Properties.IS_MAIN_EXCHANGE, false);
        exchange.removeProperty(Properties.CHAIN_TIME_OUT_AFTER);
        exchange.removeProperty(Properties.SPLIT_ASYNC_BRANCH);
        if (chainLogger == null || !(exchange.getContext().getDebugger() instanceof CamelDebugger debugger)) {
            return;
        }
        CamelDebuggerProperties properties = propertiesService.getProperties(exchange, debugger.getDeploymentId());
        if (!chainLogger.isSplitAsyncLoggingEnabled(properties.getRuntimeProperties(exchange))) {
            return;
        }
        SplitAsyncBranch branch = SplitAsyncBranch.start(exchange);
        AtomicInteger counter = exchange.getProperty(Properties.SESSION_ACTIVE_THREAD_COUNTER, AtomicInteger.class);
        chainLogger.logSplitAsyncBranchStarted(branch.getId(), counter == null ? 0 : counter.get());
    }
}
