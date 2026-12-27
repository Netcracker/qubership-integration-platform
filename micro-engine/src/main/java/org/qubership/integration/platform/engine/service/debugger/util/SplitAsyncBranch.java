package org.qubership.integration.platform.engine.service.debugger.util;

import lombok.Getter;
import lombok.Setter;
import org.apache.camel.Endpoint;
import org.apache.camel.Exchange;
import org.apache.camel.ExchangePropertyKey;
import org.apache.camel.Route;
import org.apache.commons.lang3.StringUtils;
import org.qubership.integration.platform.engine.model.constants.CamelConstants.Properties;
import org.qubership.integration.platform.engine.service.ExecutionStatus;

public final class SplitAsyncBranch {
    @Getter
    private final String id;
    private final Throwable parentCaught;
    private final Throwable parentLast;
    private final boolean parentFailed;
    @Setter
    private volatile boolean warning;

    private SplitAsyncBranch(Exchange exchange) {
        id = resolveId(exchange);
        // Wire taps inherit the parent's exceptions. Chain logic can still read them.
        parentCaught = exchange.getProperty(ExchangePropertyKey.EXCEPTION_CAUGHT, Throwable.class);
        parentLast = exchange.getProperty(Properties.LAST_EXCEPTION, Throwable.class);
        parentFailed = Boolean.TRUE.equals(exchange.getProperty(Properties.SESSION_FAILED, Boolean.class));
    }

    public static SplitAsyncBranch start(Exchange exchange) {
        SplitAsyncBranch branch = new SplitAsyncBranch(exchange);
        exchange.setProperty(Properties.SPLIT_ASYNC_BRANCH, branch);
        return branch;
    }

    public static SplitAsyncBranch from(Exchange exchange) {
        return exchange.getProperty(Properties.SPLIT_ASYNC_BRANCH, SplitAsyncBranch.class);
    }

    public ExecutionStatus status(Exchange exchange) {
        if (warning) {
            return ExecutionStatus.COMPLETED_WITH_WARNINGS;
        }
        Throwable caught = exchange.getProperty(ExchangePropertyKey.EXCEPTION_CAUGHT, Throwable.class);
        Throwable last = exchange.getProperty(Properties.LAST_EXCEPTION, Throwable.class);
        boolean failed = Boolean.TRUE.equals(exchange.getProperty(Properties.SESSION_FAILED, Boolean.class));
        if ((caught != null && caught != parentCaught) || (last != null && last != parentLast)
                || (failed && !parentFailed)) {
            return ExecutionStatus.COMPLETED_WITH_ERRORS;
        }
        return ExecutionStatus.COMPLETED_NORMALLY;
    }

    private static String resolveId(Exchange exchange) {
        Route route = exchange.getUnitOfWork() == null ? null : exchange.getUnitOfWork().getRoute();
        if (route != null) {
            String id = directBranchId(route.getEndpoint());
            if (StringUtils.isNotBlank(id)) {
                return id;
            }
            if (StringUtils.isNotBlank(route.getRouteId())) {
                return route.getRouteId();
            }
        }
        return StringUtils.defaultIfBlank(exchange.getFromRouteId(), "unknown");
    }

    private static String directBranchId(Endpoint endpoint) {
        String uri = endpoint == null ? null : endpoint.getEndpointBaseUri();
        if (uri == null || !uri.startsWith("direct:")) {
            return null;
        }
        String name = StringUtils.removeStart(uri.substring("direct:".length()), "//");
        return StringUtils.removeEnd(StringUtils.substringBefore(name, "?"), "-on-completion");
    }
}
