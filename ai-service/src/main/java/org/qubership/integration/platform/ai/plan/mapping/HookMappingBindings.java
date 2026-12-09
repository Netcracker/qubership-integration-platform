package org.qubership.integration.platform.ai.plan.mapping;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import org.qubership.integration.platform.ai.plan.RequirementElementIntent;
import org.qubership.integration.platform.ai.plan.RequirementElementIntent.Placement;
import org.qubership.integration.platform.ai.plan.RequirementFact;
import org.qubership.integration.platform.ai.plan.RequirementFactPolarity;
import org.qubership.integration.platform.ai.qipknowledge.artifact.MappingIntent;
import org.qubership.integration.platform.ai.qipknowledge.artifact.RequirementBrief;

/**
 * Mapper-2 hooks that implement an approved mapping intent inside an owner element. The owner
 * generator writes the hook body; the bound mapping intent stays the single source of its rules and
 * frozen schema envelope.
 */
public final class HookMappingBindings {

  private static final int MAX_ITEM_ID_STEM = 40;

  private HookMappingBindings() {}

  /**
   * A hook or handler container stores {@code mappingDescription} either as a JSON object or as a
   * JSON string; {@link JsonNode#asText()} yields an empty string for the object form.
   */
  public static String mappingDescriptionJson(JsonNode container) {
    JsonNode mappingDescription = container == null ? null : container.path("mappingDescription");
    if (mappingDescription == null
        || mappingDescription.isMissingNode()
        || mappingDescription.isNull()) {
      return null;
    }
    return mappingDescription.isTextual() ? mappingDescription.asText() : mappingDescription.toString();
  }

  public static boolean hasMappingDescription(JsonNode container) {
    String mappingDescription = mappingDescriptionJson(container);
    return mappingDescription != null && !mappingDescription.isBlank();
  }

  public static boolean isMapperHook(RequirementElementIntent intent) {
    if (intent == null || intent.elementType() == null) {
      return false;
    }
    String elementType = intent.elementType().trim();
    return MappingExecutionSite.ELEMENT_TYPE.equals(elementType)
        && (intent.placement() == Placement.BEFORE_HOOK
            || intent.placement() == Placement.AFTER_HOOK);
  }

  public static List<HookBinding> mapperHooks(RequirementBrief brief) {
    if (brief == null || brief.facts() == null) {
      return List.of();
    }
    List<HookBinding> hooks = new ArrayList<>();
    for (RequirementFact fact : brief.facts()) {
      if (fact == null
          || fact.polarity() != RequirementFactPolarity.POSITIVE
          || !isMapperHook(fact.elementIntent())) {
        continue;
      }
      String mappingIntentId = fact.elementIntent().mappingIntentId();
      if (mappingIntentId == null || mappingIntentId.isBlank()) {
        continue;
      }
      hooks.add(new HookBinding(fact.sourceFactId(), fact.elementIntent(), mappingIntentId.trim()));
    }
    return List.copyOf(hooks);
  }

  public static Set<String> boundMappingIntentIds(RequirementBrief brief) {
    Set<String> ids = new LinkedHashSet<>();
    for (HookBinding hook : mapperHooks(brief)) {
      ids.add(hook.mappingIntentId());
    }
    return Set.copyOf(ids);
  }

  public static HookBinding hookFor(
      RequirementBrief brief, String ownerInteractionId, Placement placement) {
    if (ownerInteractionId == null || ownerInteractionId.isBlank()) {
      return null;
    }
    for (HookBinding hook : mapperHooks(brief)) {
      if (placement == hook.intent().placement()
          && ownerInteractionId.equals(hook.intent().ownerInteractionId())) {
        return hook;
      }
    }
    return null;
  }

  public static MappingIntent boundIntent(RequirementBrief brief, String mappingIntentId) {
    if (brief == null || mappingIntentId == null || mappingIntentId.isBlank()) {
      return null;
    }
    for (MappingIntent intent : brief.mappingIntents()) {
      if (mappingIntentId.equals(intent.mappingIntentId())) {
        return intent;
      }
    }
    return null;
  }

  /**
   * Stable across EDIT runs because it derives from the approved fact identity. The fact id is
   * sanitized to the identifier alphabet element ids use, and a hash suffix keeps sanitized ids
   * apart.
   */
  public static String hookItemId(HookBinding hook) {
    String factId = hook.sourceFactId() == null ? "" : hook.sourceFactId().trim();
    StringBuilder stem = new StringBuilder();
    for (char character : factId.toCharArray()) {
      boolean ascii =
          character >= 'a' && character <= 'z'
              || character >= 'A' && character <= 'Z'
              || character >= '0' && character <= '9'
              || character == '-'
              || character == '_';
      stem.append(ascii ? character : '-');
      if (stem.length() >= MAX_ITEM_ID_STEM) {
        break;
      }
    }
    return "mapper-" + stem + "-" + Integer.toHexString(factId.hashCode());
  }

  public record HookBinding(
      String sourceFactId, RequirementElementIntent intent, String mappingIntentId) {}
}
