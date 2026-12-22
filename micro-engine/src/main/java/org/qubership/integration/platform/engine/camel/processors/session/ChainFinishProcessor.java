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

package org.qubership.integration.platform.engine.camel.processors.session;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import jakarta.inject.Named;
import lombok.extern.slf4j.Slf4j;
import org.apache.camel.Exchange;
import org.apache.camel.Processor;
import org.apache.commons.lang3.StringUtils;
import org.qubership.integration.platform.engine.errorhandling.errorcode.ErrorCode;
import org.qubership.integration.platform.engine.metadata.ChainInfo;
import org.qubership.integration.platform.engine.metadata.DeploymentInfo;
import org.qubership.integration.platform.engine.metadata.util.MetadataUtil;
import org.qubership.integration.platform.engine.model.ChainRuntimeProperties;
import org.qubership.integration.platform.engine.model.constants.CamelConstants;
import org.qubership.integration.platform.engine.model.constants.CamelConstants.Properties;
import org.qubership.integration.platform.engine.model.logging.SessionsLoggingLevel;
import org.qubership.integration.platform.engine.service.ExecutionStatus;
import org.qubership.integration.platform.engine.service.SdsService;
import org.qubership.integration.platform.engine.service.debugger.CamelDebugger;
import org.qubership.integration.platform.engine.service.debugger.ChainRuntimePropertiesService;
import org.qubership.integration.platform.engine.service.debugger.kafkareporting.SessionsKafkaReportingService;
import org.qubership.integration.platform.engine.service.debugger.logging.AbstractChainLogger;
import org.qubership.integration.platform.engine.service.debugger.metrics.MetricsService;
import org.qubership.integration.platform.engine.service.debugger.sessions.SessionsService;
import org.qubership.integration.platform.engine.service.debugger.util.DebuggerUtils;
import org.qubership.integration.platform.engine.service.debugger.util.PayloadExtractor;
import org.qubership.integration.platform.engine.service.debugger.util.SplitAsyncBranch;
import org.qubership.integration.platform.engine.util.ExchangeUtil;
import org.qubership.integration.platform.engine.util.InjectUtil;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

@ApplicationScoped
@Slf4j
@Named("chainFinishProcessor")
public class ChainFinishProcessor implements Processor {

    private final MetricsService metricsService;
    private final ChainRuntimePropertiesService propertiesService;
    private final Optional<SessionsService> sessionsService;
    private final Optional<SessionsKafkaReportingService> sessionsKafkaReportingService;
    private final Optional<SdsService> sdsService;
    private final AbstractChainLogger chainLogger;
    private final PayloadExtractor payloadExtractor;
    private final ConcurrentHashMap<String, Long> syncDurationMap = new ConcurrentHashMap<>();

    @Inject
    public ChainFinishProcessor(MetricsService metricsService,
                                ChainRuntimePropertiesService propertiesService,
                                Instance<SessionsService> sessionsService,
                                Instance<SessionsKafkaReportingService> sessionsKafkaReportingService,
                                Instance<SdsService> sdsService,
                                AbstractChainLogger chainLogger, PayloadExtractor payloadExtractor) {
        this.metricsService = metricsService;
        this.propertiesService = propertiesService;
        this.sessionsService = InjectUtil.injectOptional(sessionsService);
        this.sessionsKafkaReportingService = InjectUtil.injectOptional(sessionsKafkaReportingService);
        this.sdsService = InjectUtil.injectOptional(sdsService);
        this.chainLogger = chainLogger;
        this.payloadExtractor = payloadExtractor;
    }

    @Override
    public void process(Exchange exchange) throws Exception {
        ChainInfo chainInfo = MetadataUtil.getBean(exchange, DeploymentInfo.class).getChain();

        AtomicInteger sessionActiveThreadCounter = exchange.getProperty(
            Properties.SESSION_ACTIVE_THREAD_COUNTER, null, AtomicInteger.class);
        if (sessionActiveThreadCounter == null) {
            log.error("Property {} is null, please re-create snapshot and redeploy related chain",
                Properties.SESSION_ACTIVE_THREAD_COUNTER);
        }

        long currentThreadId = Thread.currentThread().threadId();
        ExecutionStatus currentExchangeStatus = DebuggerUtils.extractExecutionStatus(exchange);
        Map<Long, ExecutionStatus> threadsStatuses =
            exchange.getProperty(Properties.THREAD_SESSION_STATUSES, Map.class);
        if (threadsStatuses == null) {
            log.warn("Can't find thread session statuses for current thread {}", currentThreadId);
            threadsStatuses = new HashMap<>();
        }
        threadsStatuses.merge(currentThreadId, currentExchangeStatus, ExecutionStatus::computeHigherPriorityStatus);

        String sessionId = ExchangeUtil.getSessionId(exchange);
        Boolean isMainExchange = exchange.getProperty(Properties.IS_MAIN_EXCHANGE, false, Boolean.class);

        trackSyncDurationIfMainExchange(exchange, sessionId, isMainExchange);

        int remainingThreads = sessionActiveThreadCounter == null
                ? 0
                : sessionActiveThreadCounter.decrementAndGet();
        SplitAsyncBranch branch = Boolean.TRUE.equals(isMainExchange) ? null : SplitAsyncBranch.from(exchange);
        if (branch != null && chainLogger.isSplitAsyncLoggingEnabled(exchange)) {
            chainLogger.logSplitAsyncBranchFinished(branch.getId(), branch.status(exchange), remainingThreads);
        }

        // finish session if this is the last thread
        if (remainingThreads <= 0) {
            finishLastThread(exchange, sessionId, threadsStatuses, chainInfo);
        }
    }

    private void trackSyncDurationIfMainExchange(Exchange exchange, String sessionId, Boolean isMainExchange) {
        if (Boolean.TRUE.equals(isMainExchange)) {
            Long startedMs = exchange.getProperty(CamelConstants.Properties.START_TIME_MS, Long.class);
            long syncDuration;
            if (startedMs != null) {
                syncDuration = System.currentTimeMillis() - startedMs;
            } else {
                String started = exchange.getProperty(CamelConstants.Properties.START_TIME, String.class);
                syncDuration = Duration.between(
                        LocalDateTime.parse(started).atZone(ZoneId.systemDefault()).toInstant(),
                        Instant.now()).toMillis();
            }
            syncDurationMap.merge(sessionId, syncDuration, Long::sum);
        }
    }

    private void finishLastThread(Exchange exchange, String sessionId,
            Map<Long, ExecutionStatus> threadsStatuses, ChainInfo chainInfo) {
        CamelDebugger camelDebugger = ((CamelDebugger) exchange.getContext().getDebugger());
        ChainRuntimeProperties runtimeProperties = propertiesService.getRuntimeProperties(exchange);

        ExecutionStatus executionStatus = aggregateExecutionStatus(threadsStatuses);

        String started = exchange.getProperty(CamelConstants.Properties.START_TIME, String.class);
        String finished = LocalDateTime.now(ZoneId.systemDefault()).toString();
        SessionsLoggingLevel sessionLevel = runtimeProperties.calculateSessionLevel(exchange);
        Long startedMs = exchange.getProperty(CamelConstants.Properties.START_TIME_MS, Long.class);
        long duration;
        if (startedMs != null) {
            duration = System.currentTimeMillis() - startedMs;
        } else {
            duration = Duration.between(
                    LocalDateTime.parse(started).atZone(ZoneId.systemDefault()).toInstant(),
                    LocalDateTime.parse(finished).atZone(ZoneId.systemDefault()).toInstant()).toMillis();
        }

        handleSingleElementLogging(exchange, sessionId, executionStatus, sessionLevel);
        camelDebugger.finishCheckpointSession(exchange, sessionId, executionStatus, duration);
        ExecutionStatus finalExecutionStatus = executionStatus;
        sessionsService.ifPresent(svc -> svc.finishSession(exchange, finalExecutionStatus, finished, duration,
                syncDurationMap.getOrDefault(sessionId, 0L)));
        syncDurationMap.remove(sessionId);
        handleExchangeLogging(exchange, runtimeProperties, executionStatus, duration);
        handleDptEvents(exchange, sessionId, runtimeProperties, executionStatus);
        handleMetrics(exchange, chainInfo, executionStatus, duration);
        handleSds(exchange, executionStatus);
    }

    private ExecutionStatus aggregateExecutionStatus(Map<Long, ExecutionStatus> threadsStatuses) {
        ExecutionStatus executionStatus = ExecutionStatus.COMPLETED_NORMALLY;
        for (Entry<Long, ExecutionStatus> entry : threadsStatuses.entrySet()) {
            executionStatus = ExecutionStatus.computeHigherPriorityStatus(entry.getValue(), executionStatus);
        }
        return executionStatus;
    }

    private void handleSingleElementLogging(Exchange exchange, String sessionId,
            ExecutionStatus executionStatus, SessionsLoggingLevel sessionLevel) {
        if (ExecutionStatus.COMPLETED_WITH_ERRORS.equals(executionStatus)
                && (sessionLevel == SessionsLoggingLevel.ERROR || sessionLevel == SessionsLoggingLevel.INFO)) {
            sessionsService.ifPresent(svc -> {
                String sessionElementId = svc.moveFromSingleElCacheToCommonCache(sessionId);
                if (StringUtils.isNotEmpty(sessionElementId)) {
                    svc.logSessionElementAfter(
                            exchange,
                            exchange.getProperty(Properties.LAST_EXCEPTION, Exception.class),
                            sessionId, sessionElementId);
                }
            });
        }
    }

    private void handleExchangeLogging(Exchange exchange,
            ChainRuntimeProperties runtimeProperties, ExecutionStatus executionStatus, long duration) {
        org.qubership.integration.platform.engine.model.logging.SessionLogDetails details = runtimeProperties.getSessionLogDetails();
        if (details == null) {
            details = org.qubership.integration.platform.engine.model.logging.SessionLogDetails.OFF;
        }
        if (runtimeProperties.getLogLoggingLevel().isInfoLevel()
                || details.isExchangeLogEnabled()) {
            chainLogger.logExchangeFinished(exchange, executionStatus, duration);
        }
    }

    private void handleDptEvents(Exchange exchange, String sessionId,
            ChainRuntimeProperties runtimeProperties, ExecutionStatus executionStatus) {
        if (runtimeProperties.isDptEventsEnabled() && sessionsKafkaReportingService.isPresent()) {
            try {
                String parentSessionId = exchange.getProperty(
                    CamelConstants.Properties.CHECKPOINT_INTERNAL_PARENT_SESSION_ID, String.class);
                String originalSessionId = exchange.getProperty(
                    CamelConstants.Properties.CHECKPOINT_INTERNAL_ORIGINAL_SESSION_ID, String.class);
                sessionsKafkaReportingService.get().sendFinishedEvent(exchange, sessionId,
                    originalSessionId, parentSessionId, executionStatus);
            } catch (Exception e) {
                log.error("Failed to send DPT events", e);
            }
        }
    }

    private void handleMetrics(Exchange exchange, ChainInfo chainInfo,
            ExecutionStatus executionStatus, long duration) {
        if (ExecutionStatus.COMPLETED_WITH_WARNINGS.equals(executionStatus)
                || ExecutionStatus.COMPLETED_WITH_ERRORS.equals(executionStatus)) {
            try {
                metricsService.processChainFailure(
                        chainInfo,
                        exchange.getProperty(Properties.LAST_EXCEPTION_ERROR_CODE, ErrorCode.UNEXPECTED_BUSINESS_ERROR, ErrorCode.class));
            } catch (Exception e) {
                log.warn("Failed to create chains failures metric data", e);
            }
        }
        try {
            metricsService.processSessionFinish(chainInfo, executionStatus.toString(), duration);
        } catch (Exception e) {
            log.warn("Failed to create metrics data", e);
        }
    }

    private void handleSds(Exchange exchange, ExecutionStatus executionStatus) {
        String sdsExecutionId = exchange.getProperty(CamelConstants.Properties.SDS_EXECUTION_ID_PROP, String.class);
        if (sdsExecutionId != null && sdsService.isPresent()) {
            if (ExecutionStatus.COMPLETED_WITH_ERRORS.equals(executionStatus)) {
                sdsService.get().setJobInstanceFailed(sdsExecutionId,
                    DebuggerUtils.getExceptionFromExchange(exchange));
            } else {
                sdsService.get().setJobInstanceFinished(sdsExecutionId);
            }
        }
    }
}
