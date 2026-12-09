/**
 * Shown failing: dropping the secret name from the reference selected the common variable of the
 * same name. The receiver check expected A with HTTP 200 and got a downstream failure (HTTP 500).
 * Shown failing: skipping the second deployment kept the gateway pointed at A. The final request
 * reached A after pod replacement and failed the assertion for B.
 */
import { test } from "../../support/fixtures.js";
import { ENGINE_CASE_TIMEOUT, MICRO_READY_TIMEOUT } from "../../support/corpus.js";
import {
  senderCase,
  routesCommonBaseUrl,
  routesSecuredBaseUrl,
  routesVariableHost,
  routesGraphqlBaseUrl,
  serviceCallSwitchesOnRedeploy,
  switchesOnRedeploy,
} from "../../support/sender-url.js";

test.describe("external sender URL variables on micro", { tag: ["@catalog", "@engine", "@infra", "@slow"] }, () => {
  test.describe.configure({ timeout: ENGINE_CASE_TIMEOUT + MICRO_READY_TIMEOUT });

  test("HTTP Sender routes a common base URL", senderCase(routesCommonBaseUrl));
  test("HTTP Sender routes a secured base URL", senderCase(routesSecuredBaseUrl));
  test("HTTP Sender routes a host variable after a literal scheme", senderCase(routesVariableHost));
  test("GraphQL Sender routes a common base URL", senderCase(routesGraphqlBaseUrl));
  test("Service Call keeps its address until redeploy", senderCase(serviceCallSwitchesOnRedeploy));
  test("micro HTTP Sender switches URL on redeploy", senderCase(switchesOnRedeploy));
});
