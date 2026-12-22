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

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import org.apache.camel.Exchange;
import org.apache.camel.Processor;
import org.qubership.integration.platform.engine.model.constants.CamelConstants.Properties;
import org.qubership.integration.platform.engine.service.debugger.logging.AbstractChainLogger;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

@ApplicationScoped
@Named("splitAsyncProcessor")
public class SplitAsyncProcessor implements Processor {

    private final AbstractChainLogger chainLogger;

    public SplitAsyncProcessor() {
        this(null);
    }

    @Inject
    public SplitAsyncProcessor(AbstractChainLogger chainLogger) {
        this.chainLogger = chainLogger;
    }

    @Override
    public void process(Exchange exchange) throws Exception {
        exchange.setProperty(Properties.IS_MAIN_EXCHANGE, false);
        exchange.removeProperty(Properties.CHAIN_TIME_OUT_AFTER);
        exchange.setProperty(Properties.SPLIT_ASYNC_BRANCH_WARNING, new AtomicBoolean());
        if (chainLogger == null) {
            return;
        }
        exchange.setProperty(
                Properties.SPLIT_ASYNC_BRANCH_ID,
                AbstractChainLogger.resolveCurrentSplitAsyncBranchId(exchange));
        AtomicInteger activeThreadCounter = exchange.getProperty(
                Properties.SESSION_ACTIVE_THREAD_COUNTER, null, AtomicInteger.class);
        int activeThreads = activeThreadCounter == null ? 0 : activeThreadCounter.get();
        chainLogger.logSplitAsyncBranchStarted(exchange, activeThreads);
    }
}
