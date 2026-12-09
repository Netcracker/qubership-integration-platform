package org.qubership.integration.platform.ai.qipknowledge.patch;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

class HookIdentityPreservationTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  @Test
  void partialMapperPatchKeepsTypeAndOtherKeys() throws Exception {
    String current =
        "{\"type\":\"mapper-2\",\"id\":\"mapper-fact-1-1\",\"throwException\":true,"
            + "\"mappingDescription\":{\"actions\":[]}}";

    JsonNode merged =
        MAPPER.readTree(
            HookIdentityPreservation.preserve(
                "service-call",
                "before",
                "{\"mappingDescription\":{\"actions\":[1]}}",
                current));

    assertEquals("mapper-2", merged.path("type").asText());
    assertEquals("mapper-fact-1-1", merged.path("id").asText());
    assertTrue(merged.path("throwException").asBoolean());
    assertEquals(1, merged.path("mappingDescription").path("actions").get(0).asInt());
  }

  @Test
  void partialScriptPatchKeepsTheStoredBody() throws Exception {
    JsonNode merged =
        MAPPER.readTree(
            HookIdentityPreservation.preserve(
                "service-call",
                "before",
                "{\"type\":\"script\"}",
                "{\"type\":\"script\",\"script\":\"return 1\"}"));

    assertEquals("return 1", merged.path("script").asText());
  }

  @Test
  void mappingBodyWithoutTypeConvertsAScriptHook() throws Exception {
    JsonNode merged =
        MAPPER.readTree(
            HookIdentityPreservation.preserve(
                "service-call",
                "before",
                "{\"mappingDescription\":{\"actions\":[]}}",
                "{\"type\":\"script\",\"script\":\"return 1\",\"throwException\":true}"));

    assertEquals("mapper-2", merged.path("type").asText());
    assertFalse(merged.has("script"), merged.toString());
    assertTrue(merged.path("throwException").asBoolean());
  }

  @Test
  void explicitMechanismSwitchDoesNotCopyTheOtherBody() throws Exception {
    JsonNode merged =
        MAPPER.readTree(
            HookIdentityPreservation.preserve(
                "service-call",
                "before",
                "{\"type\":\"mapper-2\",\"mappingDescription\":{\"actions\":[]}}",
                "{\"type\":\"script\",\"script\":\"return 1\"}"));

    assertEquals("mapper-2", merged.path("type").asText());
    assertFalse(merged.has("script"), merged.toString());
  }

  @Test
  void otherPropertiesStayUntouched() {
    String incoming = "{\"mappingDescription\":{\"a\":1}}";

    assertEquals(
        incoming,
        HookIdentityPreservation.preserve(
            "script", "mappingDescription", incoming, "{\"mappingDescription\":{\"a\":0}}"));
  }
}
