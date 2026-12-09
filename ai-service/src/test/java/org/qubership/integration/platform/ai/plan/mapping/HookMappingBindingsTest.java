package org.qubership.integration.platform.ai.plan.mapping;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.ai.plan.RequirementElementIntent;
import org.qubership.integration.platform.ai.plan.RequirementElementIntent.Placement;
import org.qubership.integration.platform.ai.plan.RequirementFact;
import org.qubership.integration.platform.ai.plan.RequirementFactKind;
import org.qubership.integration.platform.ai.plan.RequirementFactPolarity;
import org.qubership.integration.platform.ai.qipknowledge.artifact.MappingIntent;
import org.qubership.integration.platform.ai.qipknowledge.artifact.MappingPort;
import org.qubership.integration.platform.ai.qipknowledge.artifact.RequirementBrief;

class HookMappingBindingsTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  @Test
  void mapperHooksKeepOnlyBoundPositiveMapperElementIntents() {
    RequirementBrief brief =
        brief(hookFact("fact-a", "node-call", "map-init"), hookFact("fact-b", "node-call", null));

    List<HookMappingBindings.HookBinding> hooks = HookMappingBindings.mapperHooks(brief);

    assertEquals(1, hooks.size());
    assertEquals("fact-a", hooks.getFirst().sourceFactId());
    assertEquals(List.of("map-init"), List.copyOf(HookMappingBindings.boundMappingIntentIds(brief)));
  }

  @Test
  void hookForMatchesOwnerAndPlacement() {
    RequirementBrief brief = brief(hookFact("fact-a", "node-call", "map-init"));

    assertEquals(
        "fact-a", HookMappingBindings.hookFor(brief, "node-call", Placement.BEFORE_HOOK).sourceFactId());
    assertNull(HookMappingBindings.hookFor(brief, "node-other", Placement.BEFORE_HOOK));
    assertNull(HookMappingBindings.hookFor(brief, "node-call", Placement.AFTER_HOOK));
  }

  @Test
  void hookItemIdIsStableForOneFactAndSeparatesSanitizedIds() {
    String first = hookItemIdFor("fact:1", "map-init");
    String sameFact = hookItemIdFor("fact:1", "map-other");
    String similarFact = hookItemIdFor("fact-1", "map-init");

    assertEquals(first, sameFact);
    assertNotEquals(first, similarFact);
    assertTrue(first.matches("mapper-[A-Za-z0-9_-]+-[0-9a-f]+"), first);
  }

  @Test
  void hookItemIdSanitizesNonAsciiFactIds() {
    String id = hookItemIdFor("факт-1", "map-init");

    assertTrue(id.matches("mapper-[A-Za-z0-9_-]+-[0-9a-f]+"), id);
  }

  @Test
  void mappingDescriptionJsonReadsObjectAndStringForms() throws Exception {
    JsonNode objectHook =
        MAPPER.readTree("{\"type\":\"mapper-2\",\"mappingDescription\":{\"actions\":[]}}");
    JsonNode stringHook =
        MAPPER.readTree("{\"type\":\"mapper-2\",\"mappingDescription\":\"{\\\"actions\\\":[]}\"}");
    JsonNode absentHook = MAPPER.readTree("{\"type\":\"mapper-2\"}");

    assertTrue(HookMappingBindings.mappingDescriptionJson(objectHook).contains("\"actions\""));
    assertTrue(HookMappingBindings.mappingDescriptionJson(stringHook).contains("\"actions\""));
    assertNull(HookMappingBindings.mappingDescriptionJson(absentHook));
    assertFalse(HookMappingBindings.hasMappingDescription(absentHook));
    assertTrue(HookMappingBindings.hasMappingDescription(objectHook));
  }

  private static String hookItemIdFor(String factId, String mappingIntentId) {
    RequirementBrief brief = brief(hookFact(factId, "node-call", mappingIntentId));
    return HookMappingBindings.hookItemId(HookMappingBindings.mapperHooks(brief).getFirst());
  }

  private static RequirementFact hookFact(
      String factId, String ownerInteractionId, String mappingIntentId) {
    return new RequirementFact(
        factId,
        RequirementFactPolarity.POSITIVE,
        RequirementFactKind.BEHAVIOR,
        null,
        "Map the hop.",
        null,
        null,
        null,
        null,
        null,
        null,
        List.of(ownerInteractionId),
        null,
        new RequirementElementIntent(
            "hook-" + factId,
            MappingExecutionSite.ELEMENT_TYPE,
            Placement.BEFORE_HOOK,
            ownerInteractionId,
            null,
            null,
            null,
            null,
            List.of(),
            List.of(),
            null,
            mappingIntentId));
  }

  private static RequirementBrief brief(RequirementFact... facts) {
    MappingIntent bound =
        new MappingIntent(
            "map-init",
            "node-call",
            MappingPort.RESPONSE,
            "node-call",
            MappingPort.REQUEST,
            List.of());
    return new RequirementBrief("Orders", List.of(), List.of(), List.of(), List.of(), "summary")
        .withFacts(List.of(facts))
        .withMappingIntents(List.of(bound));
  }
}
