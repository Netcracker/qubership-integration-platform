package org.qubership.integration.platform.ai.plan.mapping;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.ai.qipknowledge.artifact.MappingCondition;
import org.qubership.integration.platform.ai.qipknowledge.artifact.MappingIntent;
import org.qubership.integration.platform.ai.qipknowledge.artifact.MappingIntentRule;
import org.qubership.integration.platform.ai.qipknowledge.artifact.MappingPort;
import org.qubership.integration.platform.ai.qipknowledge.artifact.MappingRuleStatus;
import org.qubership.integration.platform.ai.qipknowledge.artifact.MappingSource;
import org.qubership.integration.platform.ai.qipknowledge.artifact.MappingValue;

class MappingMechanismSelectorTest {

  @Test
  void copyAndConstantRulesUseMapper2WithoutPreference() {
    MappingIntent intent =
        intent(
            List.of(
                new MappingIntentRule("$.name", "$.subject", null),
                new MappingIntentRule("\"HIGH\"", "$.priority", null)),
            null);

    assertEquals(MappingMechanism.MAPPER_2, MappingMechanismSelector.select(intent).orElse(null));
    assertTrue(MappingMechanismSelector.clarification(intent).isEmpty());
  }

  @Test
  void mapper2PreferenceKeepsMapper2ForDeclaredCopies() {
    MappingIntent intent = intent(List.of(new MappingIntentRule("$.name", "$.subject", null)), "MAPPER_2");

    assertEquals(MappingMechanism.MAPPER_2, MappingMechanismSelector.select(intent).orElse(null));
    assertTrue(MappingMechanismSelector.clarification(intent).isEmpty());
  }

  @Test
  void proseExpressionWithoutPreferenceUsesScript() {
    MappingIntent intent =
        intent(
            List.of(new MappingIntentRule("$.priority", "$.priority", "high or urgent maps to High")),
            null);

    assertEquals(MappingMechanism.SCRIPT, MappingMechanismSelector.select(intent).orElse(null));
    assertTrue(MappingMechanismSelector.clarification(intent).isEmpty());
  }

  @Test
  void emptyRulesUseScript() {
    assertEquals(MappingMechanism.SCRIPT, MappingMechanismSelector.select(intent(List.of(), null)).orElse(null));
  }

  @Test
  void canonicalTransformElementTypeNormalizesWithoutDowngradingMapper2() {
    assertEquals("mapper-2", MappingMechanismSelector.canonicalTransformElementType("mapper-2"));
    assertEquals("mapper-2", MappingMechanismSelector.canonicalTransformElementType(" mapper-2 "));
    assertEquals("condition", MappingMechanismSelector.canonicalTransformElementType("condition"));
  }

  @Test
  void scriptPreferenceSelectsScriptForEnglishAndNonEnglishExpressions() {
    MappingIntent english = scriptPreference("uppercase the name");
    MappingIntent variant = scriptPreference("mettre l'identifiant en majuscules");
    MappingIntent languageNeutral = scriptPreference("normalize the identifier");

    assertEquals(MappingMechanism.SCRIPT, MappingMechanismSelector.select(english).orElse(null));
    assertEquals(MappingMechanism.SCRIPT, MappingMechanismSelector.select(variant).orElse(null));
    assertEquals(MappingMechanism.SCRIPT, MappingMechanismSelector.select(languageNeutral).orElse(null));
    assertEquals(MappingMechanismSelector.select(english), MappingMechanismSelector.select(variant));
    assertEquals(MappingMechanismSelector.select(english), MappingMechanismSelector.select(languageNeutral));
  }

  @Test
  void offerscriptWhenNoPreferenceAndExpressionIsNotMappable() {
    MappingIntent joinRecords = intent(List.of(new MappingIntentRule("$.id", "$.id", "join records from two systems")), null);

    assertEquals(MappingMechanism.SCRIPT, MappingMechanismSelector.select(joinRecords).orElse(null));
    assertTrue(MappingMechanismSelector.clarification(joinRecords).isEmpty());
  }

  @Test
  void offHopCopyUsesScriptWithoutPreferenceAndBlocksMapper2Preference() {
    MappingIntent withoutPreference = offHopIntent(null);
    MappingIntent mapper2 = offHopIntent("MAPPER_2");

    assertEquals(MappingMechanism.SCRIPT, MappingMechanismSelector.select(withoutPreference).orElse(null));
    assertEquals(null, MappingMechanismSelector.select(mapper2).orElse(null));
    String clarification = MappingMechanismSelector.clarification(mapper2).orElseThrow();
    assertTrue(clarification.contains("off-hop source"), clarification);
    assertTrue(clarification.contains("upstream"), clarification);
  }

  @Test
  void retainedContextCopyBlocksMapper2Preference() {
    MappingIntent intent =
        intentWithValue(
            new MappingValue.Copy(new MappingSource.Context("retained")),
            "MAPPER_2");

    assertEquals(null, MappingMechanismSelector.select(intent).orElse(null));
    assertTrue(
        MappingMechanismSelector.clarification(intent).orElseThrow().contains("retained context"));
  }

  @Test
  void ruleWithoutTargetBlocksPlanningWithoutPreference() {
    MappingIntent intent = intent(List.of(new MappingIntentRule("$.name", "", null)), null);

    assertEquals(null, MappingMechanismSelector.select(intent).orElse(null));
    String clarification = MappingMechanismSelector.clarification(intent).orElseThrow();
    assertTrue(clarification.contains("(missing target)"), clarification);
    assertTrue(clarification.contains("target path"), clarification);
  }

  @Test
  void offHopSourceIsAllowedOnlyWithoutMapper2Preference() {
    assertTrue(MappingMechanismSelector.allowsOffHopSource("SCRIPT"));
    assertTrue(MappingMechanismSelector.allowsOffHopSource(null));
    assertFalse(MappingMechanismSelector.allowsOffHopSource("MAPPER_2"));
  }

  private static MappingIntent scriptPreference(String expression) {
    return intent(List.of(new MappingIntentRule("$.name", "$.subject", expression)), "SCRIPT");
  }

  private static MappingIntent offHopIntent(String preference) {
    return intentWithValue(
        new MappingValue.Copy(new MappingSource.Message("upstream", MappingPort.OUTPUT, "$.name")),
        preference);
  }

  private static MappingIntent intent(List<MappingIntentRule> rules, String preference) {
    return new MappingIntent(
        "map-init",
        "onTaskStart",
        MappingPort.OUTPUT,
        "createTask",
        MappingPort.REQUEST,
        rules,
        preference);
  }

  private static MappingIntent intentWithValue(MappingValue value, String preference) {
    MappingIntentRule rule =
        new MappingIntentRule(
            "rule-1",
            List.of(),
            "$.subject",
            value,
            MappingCondition.always(),
            MappingRuleStatus.AUTO);
    return intent(List.of(rule), preference);
  }
}
