package org.qubership.integration.platform.ai.integration.catalog.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import jakarta.ws.rs.NotAuthorizedException;
import jakarta.ws.rs.WebApplicationException;
import jakarta.ws.rs.core.Response;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;
import org.eclipse.microprofile.faulttolerance.CircuitBreaker;
import org.eclipse.microprofile.faulttolerance.Retry;
import org.eclipse.microprofile.faulttolerance.Timeout;
import org.eclipse.microprofile.faulttolerance.exceptions.TimeoutException;
import org.eclipse.microprofile.rest.client.annotation.RegisterProvider;
import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.ai.chat.ToolSession;
import org.qubership.integration.platform.ai.chat.UserTokenStore;

class CatalogResponseExceptionMapperTest {

  private final CatalogResponseExceptionMapper mapper = new CatalogResponseExceptionMapper();

  @Test
  void mapsOnlyNonRateLimitedClientResponsesToTheAbortType() {
    assertInstanceOf(CatalogNonRetryableResponseException.class, map(400));
    assertInstanceOf(CatalogNonRetryableResponseException.class, map(404));
    assertInstanceOf(WebApplicationException.class, map(429));
    assertTrue(!(map(429) instanceof CatalogNonRetryableResponseException));
    assertTrue(!(map(503) instanceof CatalogNonRetryableResponseException));
    assertInstanceOf(CatalogAccessDeniedException.class, map(401));
    assertInstanceOf(CatalogAccessDeniedException.class, map(403));
    assertTrue(!(map(404) instanceof CatalogAccessDeniedException));
  }

  @Test
  void recordsAuthRejectionsForTheBoundTurn() {
    UserTokenStore.acquire("conv-denied", "token");
    ToolSession.bind("conv-denied");
    try {
      map(404);
      assertEquals(0, UserTokenStore.rejection("conv-denied"));
      map(403);
      assertEquals(403, UserTokenStore.rejection("conv-denied"));
    } finally {
      ToolSession.clear();
      UserTokenStore.clear("conv-denied");
    }
  }

  @Test
  void bothClientsRegisterTheSharedMapperAndRetryTransientResponses() {
    assertClientFaultTolerance(CatalogRestClient.class);
    assertClientFaultTolerance(CatalogImportRestClient.class);
  }

  @Test
  void catalogClientDoesNotRetryAuthRejections() {
    List<Class<? extends Throwable>> abortOn =
        Arrays.asList(CatalogRestClient.class.getAnnotation(Retry.class).abortOn());

    assertTrue(abortOn.stream().anyMatch(type -> type.isInstance(map(401))));
    assertTrue(abortOn.stream().anyMatch(type -> type.isInstance(map(403))));
    assertTrue(abortOn.stream().anyMatch(type -> type.isInstance(new NotAuthorizedException("Bearer"))));
  }

  private RuntimeException map(int status) {
    Response response = Response.status(status).build();
    try {
      return mapper.toThrowable(response);
    } finally {
      response.close();
    }
  }

  private static void assertClientFaultTolerance(Class<?> clientType) {
    assertTrue(
        Arrays.stream(clientType.getAnnotationsByType(RegisterProvider.class))
            .anyMatch(provider -> provider.value().equals(CatalogResponseExceptionMapper.class)));
    Timeout timeout = clientType.getAnnotation(Timeout.class);
    assertEquals(10, timeout.value());
    assertEquals(ChronoUnit.SECONDS, timeout.unit());
    Retry retry = clientType.getAnnotation(Retry.class);
    assertEquals(2, retry.maxRetries());
    assertTrue(Arrays.asList(retry.retryOn()).contains(WebApplicationException.class));
    assertTrue(Arrays.asList(retry.retryOn()).contains(TimeoutException.class));
    assertEquals(CatalogNonRetryableResponseException.class, retry.abortOn()[0]);
    CircuitBreaker breaker = clientType.getAnnotation(CircuitBreaker.class);
    assertTrue(Arrays.asList(breaker.skipOn())
        .containsAll(List.of(CatalogAccessDeniedException.class, NotAuthorizedException.class)));
  }
}
