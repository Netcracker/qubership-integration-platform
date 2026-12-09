package org.qubership.integration.platform.ai.plan.mapping;

import java.util.Locale;
import java.util.Optional;
import org.qubership.integration.platform.ai.qipknowledge.artifact.MappingIntent;
import org.qubership.integration.platform.ai.qipknowledge.artifact.MappingIntentRule;
import org.qubership.integration.platform.ai.qipknowledge.artifact.MappingPort;
import org.qubership.integration.platform.ai.qipknowledge.artifact.MappingSource;
import org.qubership.integration.platform.ai.qipknowledge.artifact.MappingValue;

/**
 * Chooses mapper-2 for declarative copies and constants of declared source fields, and SCRIPT for
 * expressions, composite values, and off-hop reads. Does not silently substitute a different
 * mechanism when a preference cannot express the approved rules.
 *
 * <p>Every planner, structure, and generator caller resolves through this class, so one mapping
 * intent receives the same mechanism everywhere.
 */
public final class MappingMechanismSelector {

  private MappingMechanismSelector() {}

  /** Element type for a transform shell. Type normalization only; mapper-2 stays mapper-2. */
  public static String canonicalTransformElementType(String elementType) {
    return elementType == null ? null : elementType.trim();
  }

  public static Optional<MappingMechanism> select(MappingIntent intent) {
    if (intent == null) {
      return Optional.empty();
    }
    if (intent.rules().isEmpty()) {
      return Optional.of(MappingMechanism.SCRIPT);
    }
    Optional<MappingMechanism> preference = preference(intent);
    boolean mapper2Compatible = isMapper2Compatible(intent);
    boolean scriptCompatible = isScriptCompatible(intent);
    if (preference.isPresent()) {
      MappingMechanism wanted = preference.get();
      if (wanted == MappingMechanism.SCRIPT) {
        return scriptCompatible ? Optional.of(MappingMechanism.SCRIPT) : Optional.empty();
      }
      return mapper2Compatible ? Optional.of(MappingMechanism.MAPPER_2) : Optional.empty();
    }
    if (mapper2Compatible) {
      return Optional.of(MappingMechanism.MAPPER_2);
    }
    return scriptCompatible ? Optional.of(MappingMechanism.SCRIPT) : Optional.empty();
  }

  /**
   * Explains why a user preference cannot express the approved rules. Empty when {@link #select}
   * returned a mechanism.
   */
  public static Optional<String> clarification(MappingIntent intent) {
    if (select(intent).isPresent()) {
      return Optional.empty();
    }
    if (intent == null || intent.rules().isEmpty()) {
      return Optional.empty();
    }
    MappingMechanism wanted = preference(intent).orElse(null);
    MappingIntentRule blocking = blockingRule(intent, wanted);
    if (wanted == null) {
      return Optional.of(
          "Mapping intent '"
              + intent.mappingIntentId()
              + "' cannot be planned: rule "
              + ruleName(blocking)
              + " has no target field. Keep the brief open and supply a target path for every"
              + " rule.");
    }
    if (wanted == MappingMechanism.MAPPER_2 && blocking != null) {
      if (offHopReason(intent, blocking) != null) {
        return Optional.of(
            "Cannot use MAPPER_2 for mapping intent '"
                + intent.mappingIntentId()
                + "': rule "
                + ruleName(blocking)
                + " "
                + offHopReason(intent, blocking)
                + ". Keep the brief open and choose SCRIPT, or map a field of this hop's source"
                + " message.");
      }
      return Optional.of(
          "Cannot use MAPPER_2 for mapping intent '"
              + intent.mappingIntentId()
              + "': rule "
              + ruleName(blocking)
              + " uses expression '"
              + blocking.expression()
              + "', which requires SCRIPT. Keep the brief open and choose SCRIPT, or replace the"
              + " expression with a copy or constant of a declared field.");
    }
    if (wanted == MappingMechanism.SCRIPT && blocking != null) {
      return Optional.of(
          "Cannot use SCRIPT for mapping intent '"
              + intent.mappingIntentId()
              + "': rule "
              + ruleName(blocking)
              + " has no target field. Keep the brief open and supply a target path for every"
              + " rule, or remove the preference.");
    }
    return Optional.of(
        "Implementation preference '"
            + intent.implementationPreference()
            + "' cannot express the approved rules for mapping intent '"
            + intent.mappingIntentId()
            + "'. Choose SCRIPT or MAPPER_2, or remove the preference.");
  }

  static Optional<MappingMechanism> preference(MappingIntent intent) {
    if (intent == null) {
      return Optional.empty();
    }
    return parsePreference(intent.implementationPreference());
  }

  static Optional<MappingMechanism> parsePreference(String raw) {
    if (raw == null || raw.isBlank()) {
      return Optional.empty();
    }
    String normalized = raw.trim().toUpperCase(Locale.ROOT).replace('-', '_');
    if ("SCRIPT".equals(normalized)) {
      return Optional.of(MappingMechanism.SCRIPT);
    }
    if ("MAPPER_2".equals(normalized) || "MAPPER2".equals(normalized)) {
      return Optional.of(MappingMechanism.MAPPER_2);
    }
    return Optional.empty();
  }

  public static boolean isMapper2Preference(String raw) {
    return parsePreference(raw).orElse(null) == MappingMechanism.MAPPER_2;
  }

  /**
   * SCRIPT may copy a field that is not on this hop's source schema by reading a Camel exchange
   * property captured upstream. Mapper-2 cannot, so an off-hop source resolves to SCRIPT unless
   * the user explicitly requires MAPPER_2.
   */
  public static boolean allowsOffHopSource(String implementationPreference) {
    return !isMapper2Preference(implementationPreference);
  }

  public static boolean isConstantLiteral(String sourcePath) {
    return sourcePath != null
        && sourcePath.length() >= 2
        && sourcePath.startsWith("\"")
        && sourcePath.endsWith("\"");
  }

  static boolean isCopyPath(String sourcePath) {
    return sourcePath != null && !sourcePath.isBlank() && !isConstantLiteral(sourcePath);
  }

  static String constantValue(String sourcePath) {
    if (!isConstantLiteral(sourcePath)) {
      return sourcePath;
    }
    return sourcePath.substring(1, sourcePath.length() - 1);
  }

  private static boolean isMapper2Compatible(MappingIntent intent) {
    for (MappingIntentRule rule : intent.rules()) {
      if (rule == null || rule.targetPath().isBlank() || !isMapper2Value(intent, rule)) {
        return false;
      }
    }
    return true;
  }

  /** A declared source field of this hop, or a constant the mapper can declare itself. */
  private static boolean isMapper2Value(MappingIntent intent, MappingIntentRule rule) {
    if (rule.value() instanceof MappingValue.Copy copy) {
      return switch (copy.source()) {
        case MappingSource.Message message -> isOnHopOrigin(intent, message);
        case MappingSource.Constant constant -> true;
        case MappingSource.Context context -> false;
        case MappingSource.Outcome outcome -> false;
      };
    }
    if (rule.value() != null) {
      return false;
    }
    if (rule.descriptive()) {
      return false;
    }
    String sourcePath = rule.sourcePath();
    return isCopyPath(sourcePath) || isConstantLiteral(sourcePath);
  }

  private static boolean isOnHopOrigin(MappingIntent intent, MappingSource.Message origin) {
    String interactionId = origin.interactionId();
    if (interactionId == null || interactionId.isBlank()) {
      return true;
    }
    if (!interactionId.equals(intent.sourceRef())) {
      return false;
    }
    return origin.port() == intent.sourcePort()
        || origin.port() == MappingPort.REQUEST && intent.sourcePort() == MappingPort.RESPONSE;
  }

  private static String offHopReason(MappingIntent intent, MappingIntentRule rule) {
    if (!(rule.value() instanceof MappingValue.Copy copy)) {
      return null;
    }
    return switch (copy.source()) {
      case MappingSource.Message message ->
          isOnHopOrigin(intent, message)
              ? null
              : "reads '"
                  + message.path()
                  + "' from interaction '"
                  + message.interactionId()
                  + "', an off-hop source that requires SCRIPT";
      case MappingSource.Context context ->
          "reads retained context '" + context.contextId() + "', which requires SCRIPT";
      case MappingSource.Outcome outcome ->
          "reads the response " + outcome.field() + ", which requires SCRIPT";
      case MappingSource.Constant constant -> null;
    };
  }

  private static boolean isScriptCompatible(MappingIntent intent) {
    for (MappingIntentRule rule : intent.rules()) {
      if (rule == null || rule.targetPath().isBlank()) {
        return false;
      }
    }
    return true;
  }

  private static MappingIntentRule blockingRule(MappingIntent intent, MappingMechanism preference) {
    for (MappingIntentRule rule : intent.rules()) {
      if (rule == null) {
        continue;
      }
      if (preference == MappingMechanism.MAPPER_2
          && (rule.targetPath().isBlank() || !isMapper2Value(intent, rule))) {
        return rule;
      }
      if (preference == MappingMechanism.SCRIPT && rule.targetPath().isBlank()) {
        return rule;
      }
      if (preference == null && rule.targetPath().isBlank()) {
        return rule;
      }
    }
    return null;
  }

  private static String ruleName(MappingIntentRule rule) {
    return rule == null || rule.targetPath().isBlank() ? "(missing target)" : rule.targetPath();
  }
}
