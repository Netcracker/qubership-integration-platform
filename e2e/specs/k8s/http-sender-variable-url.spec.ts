/**
 * External calls reach a receiver through the egress gateway with an address supplied by a variable.
 * The receiver reports its identity and the request it received.
 *
 * Shown failing: the base catalog returned 500 while creating snapshots for the classic HTTP and
 * GraphQL senders whose common variable supplied the whole base URL.
 */
import { test } from "../../support/fixtures.js";
import { ENGINE_CASE_TIMEOUT } from "../../support/corpus.js";
import {
  senderCase,
  routesCommonBaseUrl,
  routesSecuredBaseUrl,
  routesVariableHost,
  routesGraphqlBaseUrl,
  routesServiceEnvironment,
} from "../../support/sender-url.js";

test.describe("external sender URL variables on classic", { tag: ["@catalog", "@engine", "@infra", "@slow"] }, () => {
  test.describe.configure({ mode: "default", timeout: ENGINE_CASE_TIMEOUT });

  test("HTTP Sender routes a common base URL", senderCase(routesCommonBaseUrl));
  test("HTTP Sender routes a secured base URL", senderCase(routesSecuredBaseUrl));
  test("HTTP Sender routes a host variable after a literal scheme", senderCase(routesVariableHost));
  test("GraphQL Sender routes a common base URL", senderCase(routesGraphqlBaseUrl));
  test("Service Call routes an environment address variable", senderCase(routesServiceEnvironment));
});
