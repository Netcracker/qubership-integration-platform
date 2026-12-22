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

package org.qubership.integration.platform.engine.service.debugger.util;

import org.apache.camel.Exchange;
import org.apache.camel.ExchangePropertyKey;
import org.qubership.integration.platform.engine.model.ChainElementType;
import org.qubership.integration.platform.engine.model.constants.CamelConstants;
import org.qubership.integration.platform.engine.model.constants.CamelConstants.Properties;
import org.qubership.integration.platform.engine.service.ExecutionStatus;
import org.qubership.integration.platform.engine.util.ExchangeUtil;

import java.util.*;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicBoolean;

public class DebuggerUtils {

    private static final String ELEMENT_STEP_PREFIX = "--";

    public static boolean isFailedOperation(Exchange exchange) {
        return exchange.getException() != null;
    }

    public static String getNodeIdFormatted(String nodeId) {
        return CamelConstants.CUSTOM_STEP_ID_PATTERN.matcher(nodeId).matches()
                ? CamelConstants.NAME_STEP_REG_EXP_PATTERN.matcher(nodeId).replaceAll("")
                : nodeId;
    }

    public static String getStepChainElementId(String fullStepId) {
        int index = fullStepId.indexOf(ELEMENT_STEP_PREFIX);
        return index < 0 ? fullStepId : fullStepId.substring(index + ELEMENT_STEP_PREFIX.length());
    }

    public static String getStepNameFormatted(String nodeId) {
        return CamelConstants.CUSTOM_STEP_ID_PATTERN.matcher(nodeId).matches()
                ? CamelConstants.UUID_STEP_REG_EXP_PATTERN.matcher(nodeId).replaceAll("")
                : nodeId;
    }

    private record ParentFailure(Throwable caught, Throwable last, boolean failed) {
    }

    public static void startAsyncBranch(Exchange exchange) {
        exchange.setProperty(Properties.SPLIT_ASYNC_BRANCH_WARNING, new AtomicBoolean());
        // A wire tap copies the parent's exception properties, which the branch may still need.
        exchange.setProperty(Properties.SPLIT_ASYNC_PARENT_FAILURE, new ParentFailure(
                exchange.getProperty(ExchangePropertyKey.EXCEPTION_CAUGHT, Throwable.class),
                exchange.getProperty(Properties.LAST_EXCEPTION, Throwable.class),
                Boolean.TRUE.equals(exchange.getProperty(Properties.SESSION_FAILED, Boolean.class))));
    }

    public static ExecutionStatus extractExecutionStatus(Exchange exchange) {
        AtomicBoolean warning = exchange.getProperty(Properties.OVERALL_STATUS_WARNING, AtomicBoolean.class);
        boolean elementWarning = Boolean.TRUE.equals(exchange.getProperty(Properties.ELEMENT_WARNING, Boolean.class));
        return resolveStatus(exchange, elementWarning || (warning != null && warning.get()), null);
    }

    public static ExecutionStatus extractBranchStatus(Exchange exchange) {
        AtomicBoolean warning = exchange.getProperty(Properties.SPLIT_ASYNC_BRANCH_WARNING, AtomicBoolean.class);
        ParentFailure parent = exchange.getProperty(Properties.SPLIT_ASYNC_PARENT_FAILURE, ParentFailure.class);
        return resolveStatus(exchange, warning != null && warning.get(), parent);
    }

    private static ExecutionStatus resolveStatus(Exchange exchange, boolean warning, ParentFailure parent) {
        if (warning) {
            return ExecutionStatus.COMPLETED_WITH_WARNINGS;
        }

        Throwable caught = exchange.getProperty(ExchangePropertyKey.EXCEPTION_CAUGHT, Throwable.class);
        Throwable last = exchange.getProperty(Properties.LAST_EXCEPTION, Throwable.class);
        boolean failed = exchange.getProperty(Properties.SESSION_FAILED, Boolean.FALSE, Boolean.class);
        if (parent != null) {
            if (caught == parent.caught()) {
                caught = null;
            }
            if (last == parent.last()) {
                last = null;
            }
            failed = failed && !parent.failed();
        }
        if (caught != null || failed || last != null) {
            return ExecutionStatus.COMPLETED_WITH_ERRORS;
        }
        return ExecutionStatus.COMPLETED_NORMALLY;
    }

    public static void removeStepPropertyFromAllExchanges(Exchange exchange,
        String sessionElementId) {
        String sessionId = ExchangeUtil.getSessionId(exchange);
        ConcurrentMap<String, Exchange> exchanges = (ConcurrentMap<String, Exchange>) exchange.getProperty(
            Properties.EXCHANGES, ConcurrentMap.class).get(sessionId);
        if (exchanges != null) {
            exchanges.forEach((id, value) -> value.getProperty(Properties.STEPS, Deque.class)
                    .removeIf(step -> step.equals(sessionElementId)));
        }
    }

    public static String getNodeIdForExecutionMap(String nodeId, String splitId) {
        return splitId == null ? nodeId : (nodeId + splitId);
    }

    public static ExecutionStatus computeExecutionStatus(Exchange exchange, Exception externalException,
            String camelElementName) {
        Exception exception = exchange.getException() != null ? exchange.getException() : externalException;
        if (ChainElementType.isExceptionHandleElement(ChainElementType.fromString(camelElementName))
                && exception == null
                && Boolean.TRUE.equals(exchange.getProperty(Properties.ELEMENT_WARNING, Boolean.class))) {
            return ExecutionStatus.COMPLETED_WITH_WARNINGS;
        }
        if (exception != null) {
            return ExecutionStatus.COMPLETED_WITH_ERRORS;
        }
        if (Boolean.TRUE.equals(exchange.getProperty(Properties.ELEMENT_FAILED, Boolean.class))) {
            return ExecutionStatus.COMPLETED_WITH_ERRORS;
        }
        return ExecutionStatus.COMPLETED_NORMALLY;
    }

    public static Throwable getExceptionFromExchange(Exchange exchange) {
        Throwable exception = exchange.getProperty(ExchangePropertyKey.EXCEPTION_CAUGHT, Throwable.class);
        if (exception == null) {
            exception = exchange.getProperty(CamelConstants.Properties.LAST_EXCEPTION, Throwable.class);
        }
        if (exception == null) {
            exception = exchange.getException();
        }
        return exception;
    }

    public static void setOverallWarning(Exchange exchange, boolean value) {
        setWarning(exchange, Properties.OVERALL_STATUS_WARNING, value);
        setWarning(exchange, Properties.SPLIT_ASYNC_BRANCH_WARNING, value);
    }

    private static void setWarning(Exchange exchange, String property, boolean value) {
        AtomicBoolean warning = exchange.getProperty(property, AtomicBoolean.class);
        if (warning != null) {
            warning.set(value);
        }
    }
}
