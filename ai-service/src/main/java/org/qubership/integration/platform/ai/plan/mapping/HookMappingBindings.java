package org.qubership.integration.platform.ai.plan.mapping;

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

  private HookMappingBindings() {}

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

  /** Stable across EDIT runs because it derives from the approved fact identity. */
  public static String hookItemId(HookBinding hook) {
    String factId = hook.sourceFactId() == null ? "" : hook.sourceFactId().trim();
    StringBuilder id = new StringBuilder("mapper-");
    for (char character : factId.toCharArray()) {
      id.append(Character.isLetterOrDigit(character) || character == '-' || character == '_'
          ? character
          : '-');
    }
    return id.toString();
  }

  public record HookBinding(
      String sourceFactId, RequirementElementIntent intent, String mappingIntentId) {}
}
