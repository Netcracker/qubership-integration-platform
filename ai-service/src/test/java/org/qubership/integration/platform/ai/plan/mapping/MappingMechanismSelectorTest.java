package org.qubership.integration.platform.ai.plan.mapping;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.node.TextNode;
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
  void copyRulesSelectMapper2WithoutPreference() {
    MappingIntent intent =
        new MappingIntent(
            "name-to-subject",
            "onTaskStart",
            MappingPort.OUTPUT,
            "createTask",
            MappingPort.REQUEST,
            List.of(
                new MappingIntentRule("name", "Subject", null),
                new MappingIntentRule("priority", "Priority", null)));

    assertEquals(MappingMechanism.MAPPER_2, MappingMechanismSelector.select(intent).orElse(null));
    assertTrue(MappingMechanismSelector.clarification(intent).isEmpty());
  }

  @Test
  void typedConstantSelectsMapper2() {
    MappingIntent intent =
        new MappingIntent(
            "constant-command",
            "onTaskStart",
            MappingPort.OUTPUT,
            "createTask",
            MappingPort.REQUEST,
            List.of(typedConstant("commandType", "completeTask")));

    assertEquals(MappingMechanism.MAPPER_2, MappingMechanismSelector.select(intent).orElse(null));
  }

  @Test
  void legacyQuotedConstantSelectsMapper2() {
    MappingIntent intent =
        new MappingIntent(
            "constant-command",
            "onTaskStart",
            MappingPort.OUTPUT,
            "createTask",
            MappingPort.REQUEST,
            List.of(new MappingIntentRule("\"completeTask\"", "commandType", null)));

    assertEquals(MappingMechanism.MAPPER_2, MappingMechanismSelector.select(intent).orElse(null));
  }

  @Test
  void expressionWithoutPreferenceUsesScript() {
    MappingIntent intent =
        new MappingIntent(
            "om-task-to-salesforce-task",
            "onTaskStart",
            MappingPort.OUTPUT,
            "createTask",
            MappingPort.REQUEST,
            List.of(
                new MappingIntentRule(
                    "priority", "Priority", "high or urgent or critical maps to High")));

    assertEquals(MappingMechanism.SCRIPT, MappingMechanismSelector.select(intent).orElse(null));
  }

  @Test
  void mapper2PreferenceWithExpressionReturnsClarificationInsteadOfSwitching() {
    MappingIntent intent =
        new MappingIntent(
            "map-init",
            "onTaskStart",
            MappingPort.OUTPUT,
            "createTask",
            MappingPort.REQUEST,
            List.of(new MappingIntentRule("name", "Subject", "uppercase the name")),
            "MAPPER_2");

    assertEquals(null, MappingMechanismSelector.select(intent).orElse(null));
    String clarification = MappingMechanismSelector.clarification(intent).orElseThrow();
    assertTrue(clarification.contains("MAPPER_2"));
    assertTrue(clarification.contains("uppercase the name"));
    assertTrue(clarification.contains("SCRIPT"));
  }

  @Test
  void emptyRulesUseScript() {
    MappingIntent intent =
        new MappingIntent(
            "om-task-to-salesforce-task",
            "onTaskStart",
            MappingPort.OUTPUT,
            "createTask",
            MappingPort.REQUEST,
            List.of());

    assertEquals(MappingMechanism.SCRIPT, MappingMechanismSelector.select(intent).orElse(null));
  }

  @Test
  void canonicalTransformElementTypeKeepsMapper2() {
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
    assertEquals(
        MappingMechanism.SCRIPT, MappingMechanismSelector.select(languageNeutral).orElse(null));
    assertEquals(
        MappingMechanismSelector.select(english), MappingMechanismSelector.select(variant));
    assertEquals(
        MappingMechanismSelector.select(english),
        MappingMechanismSelector.select(languageNeutral));
  }

  @Test
  void scriptAcceptsAnyExpressionAndOffHopSourceStaysScriptResolvable() {
    assertTrue(MappingMechanismSelector.scriptAcceptsExpression("concat first and last"));
    assertTrue(MappingMechanismSelector.scriptAcceptsExpression("mettre l'identifiant en majuscules"));
    assertTrue(MappingMechanismSelector.allowsOffHopSource("SCRIPT"));
    assertTrue(MappingMechanismSelector.allowsOffHopSource(null));
    assertFalse(MappingMechanismSelector.allowsOffHopSource("MAPPER_2"));
  }

  @Test
  void offHopTypedOriginSelectsScriptWithoutPreference() {
    MappingIntent intent =
        new MappingIntent(
            "map-result",
            "createTask",
            MappingPort.RESPONSE,
            "onTaskResult",
            MappingPort.REQUEST,
            List.of(
                typedCopy(
                    "processId",
                    new MappingSource.Message("onTaskStart", MappingPort.OUTPUT, "processInstanceId"))));

    assertEquals(MappingMechanism.SCRIPT, MappingMechanismSelector.select(intent).orElse(null));
  }

  @Test
  void offHopTypedOriginWithMapper2PreferenceReturnsClarification() {
    MappingIntent intent =
        new MappingIntent(
            "map-result",
            "createTask",
            MappingPort.RESPONSE,
            "onTaskResult",
            MappingPort.REQUEST,
            List.of(
                typedCopy(
                    "processId",
                    new MappingSource.Message("onTaskStart", MappingPort.OUTPUT, "processInstanceId"))),
            "MAPPER_2");

    assertEquals(null, MappingMechanismSelector.select(intent).orElse(null));
    String clarification = MappingMechanismSelector.clarification(intent).orElseThrow();
    assertTrue(clarification.contains("off-hop"));
    assertTrue(clarification.contains("SCRIPT"));
  }

  @Test
  void retainedContextSourceSelectsScript() {
    MappingIntent intent =
        new MappingIntent(
            "map-context",
            "createTask",
            MappingPort.REQUEST,
            "node-call",
            MappingPort.REQUEST,
            List.of(
                typedCopy("orderId", new MappingSource.Context("orders/order-id"))));

    assertEquals(MappingMechanism.SCRIPT, MappingMechanismSelector.select(intent).orElse(null));
  }

  @Test
  void requestSchemaOnResponseHopStaysOnHop() {
    MappingIntent intent =
        new MappingIntent(
            "map-request-on-response",
            "createTask",
            MappingPort.RESPONSE,
            "onTaskResult",
            MappingPort.REQUEST,
            List.of(
                typedCopy(
                    "processId",
                    new MappingSource.Message("createTask", MappingPort.REQUEST, "processInstanceId"))));

    assertEquals(MappingMechanism.MAPPER_2, MappingMechanismSelector.select(intent).orElse(null));
  }

  @Test
  void scriptCompatibilityDoesNotRequireEnglishExpressionWords() {
    MappingIntent joinRecords = scriptPreference("join records from two systems");

    assertEquals(MappingMechanism.SCRIPT, MappingMechanismSelector.select(joinRecords).orElse(null));
    assertTrue(MappingMechanismSelector.clarification(joinRecords).isEmpty());
  }

  private static MappingIntent scriptPreference(String expression) {
    return new MappingIntent(
        "map-init",
        "onTaskStart",
        MappingPort.OUTPUT,
        "createTask",
        MappingPort.REQUEST,
        List.of(new MappingIntentRule("name", "Subject", expression)),
        "SCRIPT");
  }

  private static MappingIntentRule typedCopy(String targetPath, MappingSource source) {
    return new MappingIntentRule(
        "copy",
        List.of("fact-copy"),
        targetPath,
        new MappingValue.Copy(source),
        MappingCondition.always(),
        MappingRuleStatus.USER_DEFINED);
  }

  private static MappingIntentRule typedConstant(String targetPath, String value) {
    return new MappingIntentRule(
        "constant",
        List.of("fact-constant"),
        targetPath,
        new MappingValue.Copy(new MappingSource.Constant(TextNode.valueOf(value))),
        MappingCondition.always(),
        MappingRuleStatus.USER_DEFINED);
  }
}
