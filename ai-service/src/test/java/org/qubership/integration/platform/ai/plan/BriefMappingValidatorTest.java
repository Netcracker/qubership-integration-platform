package org.qubership.integration.platform.ai.plan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.ai.plan.mapping.MappingContractEvaluation;
import org.qubership.integration.platform.ai.plan.mapping.MappingFindingCode;
import org.qubership.integration.platform.ai.plan.mapping.MappingRuleFinding;
import org.qubership.integration.platform.ai.qipknowledge.artifact.MappingContract;
import org.qubership.integration.platform.ai.qipknowledge.artifact.MappingIntent;
import org.qubership.integration.platform.ai.qipknowledge.artifact.MappingIntentRule;
import org.qubership.integration.platform.ai.qipknowledge.artifact.MappingPort;
import org.qubership.integration.platform.ai.qipknowledge.artifact.MappingRuleStatus;
import org.qubership.integration.platform.ai.qipknowledge.artifact.RequirementBrief;

class BriefMappingValidatorTest {

  @Test
  void normalizationPreservesRetainedContextConditionAndFactIdentity() {
    var rule = new MappingIntentRule("result-id", List.of("response-execution-id"), "executionId",
        new org.qubership.integration.platform.ai.qipknowledge.artifact.MappingValue.Copy(
            new org.qubership.integration.platform.ai.qipknowledge.artifact.MappingSource.Context("saved-execution")),
        new org.qubership.integration.platform.ai.qipknowledge.artifact.MappingCondition(
            org.qubership.integration.platform.ai.qipknowledge.artifact.MappingCondition.When.SUCCESS, "create-task"),
        MappingRuleStatus.USER_DEFINED);

    var classified = BriefMappingValidator.classify(List.of(rule),
        MappingContract.unknown(), MappingContract.unknown());

    assertEquals(List.of(rule.withTargetPath("$.executionId")), classified);
  }

  private static final MappingContract SOURCE =
      MappingContract.of(
          new MappingContract.Field("$.orderId", "string", true),
          new MappingContract.Field("$.userId", "string", true),
          new MappingContract.Field("$.name", "string", true),
          new MappingContract.Field("$.createdAt", "string", false),
          new MappingContract.Field("$.status", "string", false));

  private static final MappingContract TARGET =
      MappingContract.of(
          new MappingContract.Field("$.orderId", "string", true),
          new MappingContract.Field("$.personId", "string", true),
          new MappingContract.Field("$.fullName", "string", true),
          new MappingContract.Field("$.registrationDate", "string", false),
          new MappingContract.Field("$.state", "string", false),
          new MappingContract.Field("$.nickname", "string", false));

  @Test
  void groupsFiveRulesIntoOneIntentForOneBoundary() {
    Optional<MappingIntent> intent =
        BriefMappingValidator.validateBoundary(
            "map-init",
            "trigger-1",
            MappingPort.OUTPUT,
            "call-1",
            MappingPort.REQUEST,
            List.of(
                new MappingIntentRule("$.orderId", "$.orderId", null, MappingRuleStatus.AUTO),
                new MappingIntentRule("$.userId", "$.personId", null, MappingRuleStatus.PROPOSED),
                new MappingIntentRule("$.name", "$.fullName", null, MappingRuleStatus.PROPOSED),
                new MappingIntentRule(
                    "$.createdAt", "$.registrationDate", null, MappingRuleStatus.PROPOSED),
                new MappingIntentRule("$.status", "$.state", null, MappingRuleStatus.PROPOSED)),
            SOURCE,
            TARGET);

    assertTrue(intent.isPresent());
    assertEquals("map-init", intent.get().mappingIntentId());
    assertEquals(MappingPort.OUTPUT, intent.get().sourcePort());
    assertEquals(MappingPort.REQUEST, intent.get().targetPort());
    assertEquals(5, intent.get().rules().size());
    assertEquals(MappingRuleStatus.AUTO, intent.get().rules().getFirst().status());
    assertEquals(MappingRuleStatus.PROPOSED, intent.get().rules().get(1).status());
  }

  @Test
  void identityOnlyAutoCollapsesToPassThrough() {
    Optional<MappingIntent> intent =
        BriefMappingValidator.validateBoundary(
            "map-init",
            "trigger-1",
            MappingPort.OUTPUT,
            "call-1",
            MappingPort.REQUEST,
            List.of(new MappingIntentRule("$.orderId", "$.orderId", null, MappingRuleStatus.AUTO)),
            SOURCE,
            MappingContract.of(new MappingContract.Field("$.orderId", "string", true)));

    assertTrue(intent.isEmpty());
  }

  @Test
  void keepsAutoVisibleWhenGroupedWithProposedRules() {
    Optional<MappingIntent> intent =
        BriefMappingValidator.validateBoundary(
            "map-init",
            "trigger-1",
            MappingPort.OUTPUT,
            "call-1",
            MappingPort.REQUEST,
            List.of(
                new MappingIntentRule("$.orderId", "$.orderId", null),
                new MappingIntentRule("$.userId", "$.personId", null)),
            SOURCE,
            TARGET);

    assertTrue(intent.isPresent());
    assertEquals(MappingRuleStatus.AUTO, intent.get().rules().getFirst().status());
    assertEquals(MappingRuleStatus.PROPOSED, intent.get().rules().get(1).status());
  }

  @Test
  void unresolvedRequiredTargetBlocksApprovalAndOptionalUnmatchedDoesNot() {
    Optional<MappingIntent> missingRequired =
        BriefMappingValidator.validateBoundary(
            "map-init",
            "trigger-1",
            MappingPort.OUTPUT,
            "call-1",
            MappingPort.REQUEST,
            List.of(new MappingIntentRule("$.orderId", "$.orderId", null)),
            SOURCE,
            TARGET);
    RequirementBrief blocked =
        briefWithIntents(List.of(missingRequired.orElseThrow()));
    assertTrue(BriefMappingValidator.blocksApproval(blocked));
    assertTrue(
        BriefMappingValidator.unresolvedRequiredMessage(blocked)
            .orElseThrow()
            .contains("$.personId"));

    Optional<MappingIntent> requiredCovered =
        BriefMappingValidator.validateBoundary(
            "map-init",
            "trigger-1",
            MappingPort.OUTPUT,
            "call-1",
            MappingPort.REQUEST,
            List.of(
                new MappingIntentRule("$.orderId", "$.orderId", null),
                new MappingIntentRule("$.userId", "$.personId", null),
                new MappingIntentRule("$.name", "$.fullName", null)),
            SOURCE,
            TARGET);
    RequirementBrief allowed = briefWithIntents(List.of(requiredCovered.orElseThrow()));
    assertFalse(BriefMappingValidator.blocksApproval(allowed));
    assertTrue(
        allowed.mappingIntents().getFirst().rules().stream()
            .noneMatch(rule -> "$.nickname".equals(rule.targetPath())));
  }

  @Test
  void groovyExpressionCoveringARequiredTargetDoesNotBlock() {
    Optional<MappingIntent> intent =
        BriefMappingValidator.validateBoundary(
            "map-request",
            "trigger-1",
            MappingPort.OUTPUT,
            "call-1",
            MappingPort.REQUEST,
            List.of(
                new MappingIntentRule("$.orderId", "$.orderId", null),
                new MappingIntentRule("$.userId", "$.personId", null),
                new MappingIntentRule(
                    "$.name",
                    "$.fullName",
                    "Use name when present; otherwise a fallback.")),
            SOURCE,
            TARGET);

    assertTrue(intent.isPresent());
    assertEquals(MappingRuleStatus.PROPOSED, intent.get().rules().get(2).status());
    assertFalse(BriefMappingValidator.blocksApproval(briefWithIntents(List.of(intent.get()))));
  }

  @Test
  void unknownContractsDoNotInventUnresolvedRequiredTargets() {
    Optional<MappingIntent> intent =
        BriefMappingValidator.validateBoundary(
            "map-init",
            "trigger-1",
            MappingPort.OUTPUT,
            "call-1",
            MappingPort.REQUEST,
            List.of(new MappingIntentRule("$.userId", "$.personId", null)),
            MappingContract.unknown(),
            MappingContract.unknown());

    assertTrue(intent.isPresent());
    assertEquals(MappingRuleStatus.PROPOSED, intent.get().rules().getFirst().status());
    assertFalse(BriefMappingValidator.blocksApproval(briefWithIntents(List.of(intent.get()))));
  }

  @Test
  void doesNotTreatDifferentNamesAsAuto() {
    Optional<MappingIntent> intent =
        BriefMappingValidator.validateBoundary(
            "map-init",
            "trigger-1",
            MappingPort.OUTPUT,
            "call-1",
            MappingPort.REQUEST,
            List.of(new MappingIntentRule("$.userId", "$.personId", null, MappingRuleStatus.AUTO)),
            SOURCE,
            TARGET);

    assertTrue(intent.isPresent());
    assertEquals(MappingRuleStatus.PROPOSED, intent.get().rules().getFirst().status());
  }

  @Test
  void bareCapturedNamesCoverRequiredJsonSchemaPaths() {
    Optional<MappingIntent> intent =
        BriefMappingValidator.validateBoundary(
            "request-subject",
            "trigger-1",
            MappingPort.OUTPUT,
            "call-1",
            MappingPort.REQUEST,
            List.of(
                new MappingIntentRule("name", "Subject", null, MappingRuleStatus.USER_DEFINED),
                new MappingIntentRule(
                    "", "Status", "Set to Not Started.", MappingRuleStatus.USER_DEFINED)),
            MappingContract.of(
                new MappingContract.Field("$.name", "string", false),
                new MappingContract.Field("$.priority", "string", false)),
            MappingContract.of(
                new MappingContract.Field("$.Subject", "string", true),
                new MappingContract.Field("$.Status", "string", false)));

    assertTrue(intent.isPresent());
    assertFalse(BriefMappingValidator.blocksApproval(briefWithIntents(List.of(intent.get()))));
    assertTrue(
        intent.get().rules().stream()
            .anyMatch(
                rule ->
                    "$.Subject".equals(rule.targetPath())
                        && rule.status() != MappingRuleStatus.UNRESOLVED));
  }

  @Test
  void userDefinedContextEchoCoversRequiredTargetsMissingFromThisHop() {
    Optional<MappingIntent> intent =
        BriefMappingValidator.validateBoundary(
            "response-result",
            "call-sf",
            MappingPort.RESPONSE,
            "call-om",
            MappingPort.REQUEST,
            List.of(
                new MappingIntentRule(
                    "", "commandType", "Set to completeTask.", MappingRuleStatus.USER_DEFINED),
                new MappingIntentRule(
                    "executionId, orderId, processId, executionNumber, taskId",
                    "executionId, orderId, processId, executionNumber, taskId",
                    "Echo preserved execution context fields.",
                    MappingRuleStatus.USER_DEFINED),
                new MappingIntentRule("id", "parameters.salesforceTaskId", null, MappingRuleStatus.USER_DEFINED)),
            MappingContract.of(
                new MappingContract.Field("$.id", "string", true),
                new MappingContract.Field("$.success", "boolean", true),
                new MappingContract.Field("$.errors", "array", true)),
            MappingContract.of(
                new MappingContract.Field("$.executionId", "string", true),
                new MappingContract.Field("$.commandType", "string", true),
                new MappingContract.Field("$.orderId", "string", true),
                new MappingContract.Field("$.processId", "string", false),
                new MappingContract.Field("$.executionNumber", "integer", false),
                new MappingContract.Field("$.taskId", "string", false),
                new MappingContract.Field("$.parameters.salesforceTaskId", "string", false)));

    assertTrue(intent.isPresent());
    assertFalse(BriefMappingValidator.blocksApproval(briefWithIntents(List.of(intent.get()))));
    assertEquals(
        7,
        intent.get().rules().stream()
            .filter(rule -> rule.status() != MappingRuleStatus.UNRESOLVED)
            .count());
  }

  @Test
  void scriptProposedEchoOfOffHopSourceIsNotUnresolved() {
    Optional<MappingIntent> intent =
        BriefMappingValidator.validateBoundary(
            "response-result",
            "createTask",
            MappingPort.RESPONSE,
            "onTaskResult",
            MappingPort.REQUEST,
            List.of(
                new MappingIntentRule(
                    "$.processInstanceId",
                    "$.processId",
                    null,
                    MappingRuleStatus.PROPOSED)),
            MappingContract.of(new MappingContract.Field("$.id", "string", true)),
            MappingContract.of(new MappingContract.Field("$.processId", "string", false)));

    assertTrue(intent.isPresent());
    assertEquals(MappingRuleStatus.PROPOSED, intent.get().rules().getFirst().status());
    assertFalse(BriefMappingValidator.blocksApproval(briefWithIntents(List.of(intent.get()))));
  }

  @Test
  void groovyExpressionDoesNotBlockWhenMapper2IsOff() {
    Optional<MappingIntent> intent =
        BriefMappingValidator.validateBoundary(
            "map-init",
            "trigger-1",
            MappingPort.OUTPUT,
            "call-1",
            MappingPort.REQUEST,
            List.of(
                new MappingIntentRule(
                    "$.name", "$.fullName", "uppercase the name", MappingRuleStatus.USER_DEFINED)),
            MappingContract.unknown(),
            MappingContract.unknown());

    assertTrue(intent.isPresent());
    assertEquals(MappingRuleStatus.USER_DEFINED, intent.get().rules().getFirst().status());
    assertFalse(BriefMappingValidator.blocksApproval(briefWithIntents(List.of(intent.get()))));
  }

  @Test
  void scriptPreferenceAcceptsPlainLanguageExpression() {
    Optional<MappingIntent> intent =
        BriefMappingValidator.validateBoundary(
            "map-init",
            "trigger-1",
            MappingPort.OUTPUT,
            "call-1",
            MappingPort.REQUEST,
            List.of(
                new MappingIntentRule(
                    "$.name", "$.fullName", "uppercase the name", MappingRuleStatus.USER_DEFINED)),
            MappingContract.unknown(),
            MappingContract.unknown(),
            "SCRIPT");

    assertTrue(intent.isPresent());
    assertEquals("SCRIPT", intent.get().implementationPreference());
    assertEquals(MappingRuleStatus.USER_DEFINED, intent.get().rules().getFirst().status());
    assertFalse(BriefMappingValidator.blocksApproval(briefWithIntents(List.of(intent.get()))));
  }

  @Test
  void unknownTargetIsNotAMissingRequiredField() {
    MappingContract taskCreate =
        MappingContract.of(new MappingContract.Field("$.Subject", "string", true));
    MappingContractEvaluation evaluated =
        BriefMappingValidator.evaluateBoundary(
            "salesforce-create-task",
            "onTaskStart",
            MappingPort.OUTPUT,
            "salesforce-create-task",
            MappingPort.REQUEST,
            List.of(
                new MappingIntentRule("$.subject", "$.Subject", null, MappingRuleStatus.PROPOSED),
                new MappingIntentRule(
                    "$.executionId",
                    "$.preserved.executionId",
                    "preserve for response",
                    MappingRuleStatus.PROPOSED)),
            MappingContract.of(
                new MappingContract.Field("$.executionId", "string", false),
                new MappingContract.Field("$.subject", "string", false)),
            taskCreate,
            null);

    assertTrue(evaluated.blocked());
    assertEquals(1, evaluated.blockerFindings().size());
    MappingRuleFinding finding = evaluated.blockerFindings().getFirst();
    assertEquals(MappingFindingCode.MAPPING_UNKNOWN_TARGET, finding.code());
    assertEquals("$.preserved.executionId", finding.targetPath());
    assertEquals("salesforce-create-task", finding.mappingIntentId());
    assertFalse(finding.message().startsWith(BriefMappingValidator.UNRESOLVED_REQUIRED_PREFIX));
    assertTrue(finding.expectedContract().contains("does not declare"));
  }

  @Test
  void inventedFieldOnAnUnrelatedApiIsUnknownTarget() {
    MappingContractEvaluation evaluated =
        BriefMappingValidator.evaluateBoundary(
            "billing-create-invoice",
            "http-trigger",
            MappingPort.OUTPUT,
            "billing-create-invoice",
            MappingPort.REQUEST,
            List.of(
                new MappingIntentRule(
                    "$.orderId", "$.notARealInvoiceField", null, MappingRuleStatus.PROPOSED)),
            MappingContract.of(new MappingContract.Field("$.orderId", "string", true)),
            MappingContract.of(new MappingContract.Field("$.invoiceId", "string", true)),
            null);

    MappingRuleFinding unknown =
        evaluated.blockerFindings().stream()
            .filter(finding -> finding.code() == MappingFindingCode.MAPPING_UNKNOWN_TARGET)
            .findFirst()
            .orElseThrow();
    assertEquals("$.notARealInvoiceField", unknown.targetPath());
    assertTrue(
        evaluated.blockerFindings().stream()
            .anyMatch(
                finding -> finding.code() == MappingFindingCode.MAPPING_MISSING_REQUIRED_TARGET
                    && "$.invoiceId".equals(finding.targetPath())));
  }

  @Test
  void missingRequiredTargetIsADistinctFinding() {
    MappingContractEvaluation evaluated =
        BriefMappingValidator.evaluateBoundary(
            "map-init",
            "trigger-1",
            MappingPort.OUTPUT,
            "call-1",
            MappingPort.REQUEST,
            List.of(new MappingIntentRule("$.orderId", "$.orderId", null)),
            SOURCE,
            TARGET,
            null);

    List<MappingRuleFinding> missing =
        evaluated.blockerFindings().stream()
            .filter(finding -> finding.code() == MappingFindingCode.MAPPING_MISSING_REQUIRED_TARGET)
            .toList();
    assertEquals(2, missing.size());
    assertEquals("$.fullName", missing.getFirst().targetPath());
    assertEquals("$.personId", missing.get(1).targetPath());
    assertTrue(
        evaluated.blockerFindings().stream()
            .noneMatch(finding -> finding.code() == MappingFindingCode.MAPPING_UNKNOWN_TARGET));
  }

  @Test
  void freeFormExpressionOnAKnownTargetIsNotUnsupportedWhileMapper2IsOff() {
    MappingContract target =
        MappingContract.of(new MappingContract.Field("$.fullName", "string", true));
    MappingContractEvaluation evaluated =
        BriefMappingValidator.evaluateBoundary(
            "map-init",
            "trigger-1",
            MappingPort.OUTPUT,
            "call-1",
            MappingPort.REQUEST,
            List.of(
                new MappingIntentRule(
                    "$.name",
                    "$.fullName",
                    "concat first and last then trim",
                    MappingRuleStatus.PROPOSED)),
            SOURCE,
            target,
            "SCRIPT");

    assertFalse(evaluated.blocked());
    assertTrue(
        evaluated.findings().stream()
            .noneMatch(finding -> finding.code() == MappingFindingCode.MAPPING_UNSUPPORTED_EXPRESSION));
    assertTrue(
        evaluated.findings().stream()
            .noneMatch(finding -> finding.code() == MappingFindingCode.MAPPING_UNKNOWN_TARGET));
    assertTrue(
        evaluated.findings().stream()
            .noneMatch(finding -> finding.code() == MappingFindingCode.MAPPING_INVALID_SOURCE));
  }

  @Test
  void mapper2PreferenceRejectsOffHopSourceAndLeavesExpressionToMechanismSelection() {
    MappingContractEvaluation offHop =
        BriefMappingValidator.evaluateBoundary(
            "response-result",
            "createTask",
            MappingPort.RESPONSE,
            "onTaskResult",
            MappingPort.REQUEST,
            List.of(
                new MappingIntentRule(
                    "copy-result",
                    List.of("fact-result"),
                    "$.processId",
                    new org.qubership.integration.platform.ai.qipknowledge.artifact.MappingValue.Copy(
                        new org.qubership.integration.platform.ai.qipknowledge.artifact.MappingSource.Message(
                            "createTask", MappingPort.REQUEST, "$.processInstanceId")),
                    org.qubership.integration.platform.ai.qipknowledge.artifact.MappingCondition.always(),
                    MappingRuleStatus.PROPOSED)),
            MappingContract.of(new MappingContract.Field("$.id", "string", true)),
            MappingContract.of(new MappingContract.Field("$.processId", "string", false)),
            "MAPPER_2");
    MappingContractEvaluation expression =
        BriefMappingValidator.evaluateBoundary(
            "map-init",
            "trigger-1",
            MappingPort.OUTPUT,
            "call-1",
            MappingPort.REQUEST,
            List.of(
                new MappingIntentRule(
                    "$.name",
                    "$.fullName",
                    "concat first and last then trim",
                    MappingRuleStatus.PROPOSED)),
            SOURCE,
            MappingContract.of(new MappingContract.Field("$.fullName", "string", true)),
            "MAPPER_2");
    assertTrue(offHop.blocked());
    assertTrue(
        offHop.findings().stream()
            .anyMatch(finding -> finding.code() == MappingFindingCode.MAPPING_INVALID_SOURCE));
    assertFalse(expression.blocked());
  }

  @Test
  void scriptContextReadIsNotAnInvalidSource() {
    MappingContractEvaluation evaluated =
        BriefMappingValidator.evaluateBoundary(
            "response-result",
            "createTask",
            MappingPort.RESPONSE,
            "onTaskResult",
            MappingPort.REQUEST,
            List.of(
                new MappingIntentRule(
                    "$.processInstanceId", "$.processId", null, MappingRuleStatus.PROPOSED)),
            MappingContract.of(new MappingContract.Field("$.id", "string", true)),
            MappingContract.of(new MappingContract.Field("$.processId", "string", false)),
            "SCRIPT");

    assertFalse(evaluated.blocked());
    assertTrue(
        evaluated.findings().stream()
            .noneMatch(finding -> finding.code() == MappingFindingCode.MAPPING_INVALID_SOURCE));
  }

  @Test
  void rewordedUnknownTargetStillFailsTheSameCheck() {
    MappingContract target =
        MappingContract.of(new MappingContract.Field("$.Subject", "string", true));
    MappingIntentRule original =
        new MappingIntentRule(
            "$.executionId",
            "$.preserved.executionId",
            "preserve for response",
            MappingRuleStatus.PROPOSED);
    MappingIntentRule reworded =
        new MappingIntentRule(
            "$.executionId",
            "$.preserved.executionId",
            "explicitly initialize preserved.executionId from inbound executionId",
            MappingRuleStatus.PROPOSED);
    MappingFindingCode first =
        BriefMappingValidator.evaluateBoundary(
                "map-request",
                "onTaskStart",
                MappingPort.OUTPUT,
                "create-task",
                MappingPort.REQUEST,
                List.of(original),
                MappingContract.of(new MappingContract.Field("$.executionId", "string", false)),
                target,
                null)
            .blockerFindings()
            .stream()
            .filter(finding -> "$.preserved.executionId".equals(finding.targetPath()))
            .findFirst()
            .orElseThrow()
            .code();
    MappingFindingCode second =
        BriefMappingValidator.evaluateBoundary(
                "map-request",
                "onTaskStart",
                MappingPort.OUTPUT,
                "create-task",
                MappingPort.REQUEST,
                List.of(reworded),
                MappingContract.of(new MappingContract.Field("$.executionId", "string", false)),
                target,
                null)
            .blockerFindings()
            .stream()
            .filter(finding -> "$.preserved.executionId".equals(finding.targetPath()))
            .findFirst()
            .orElseThrow()
            .code();
    assertEquals(MappingFindingCode.MAPPING_UNKNOWN_TARGET, first);
    assertEquals(first, second);
  }

  @Test
  void unknownContractDoesNotInventAMissingField() {
    MappingContractEvaluation evaluated =
        BriefMappingValidator.evaluateBoundary(
            "map-init",
            "trigger-1",
            MappingPort.OUTPUT,
            "call-1",
            MappingPort.REQUEST,
            List.of(
                new MappingIntentRule(
                    "$.executionId",
                    "$.preserved.executionId",
                    "preserve for response",
                    MappingRuleStatus.PROPOSED)),
            MappingContract.unknown(),
            MappingContract.unknown(),
            null);

    assertFalse(evaluated.blocked());
    assertTrue(
        evaluated.findings().stream()
            .noneMatch(
                finding ->
                    finding.code() == MappingFindingCode.MAPPING_MISSING_REQUIRED_TARGET
                        || finding.code() == MappingFindingCode.MAPPING_UNKNOWN_TARGET));
  }

  @Test
  void sameFieldNameOnTwoBoundariesIsLocatedIndependently() {
    MappingContract source = MappingContract.of(new MappingContract.Field("$.id", "string", true));
    MappingContract requestTarget =
        MappingContract.of(new MappingContract.Field("$.name", "string", true));
    MappingContract responseTarget =
        MappingContract.of(new MappingContract.Field("$.title", "string", true));
    MappingContractEvaluation request =
        BriefMappingValidator.evaluateBoundary(
            "map-request",
            "trigger",
            MappingPort.OUTPUT,
            "call-a",
            MappingPort.REQUEST,
            List.of(new MappingIntentRule("$.id", "$.id", null)),
            source,
            requestTarget,
            null);
    MappingContractEvaluation response =
        BriefMappingValidator.evaluateBoundary(
            "map-response",
            "call-a",
            MappingPort.RESPONSE,
            "call-b",
            MappingPort.REQUEST,
            List.of(new MappingIntentRule("$.id", "$.id", null)),
            source,
            responseTarget,
            null);
    MappingRuleFinding requestFinding =
        request.blockerFindings().stream()
            .filter(finding -> finding.code() == MappingFindingCode.MAPPING_UNKNOWN_TARGET)
            .findFirst()
            .orElseThrow();
    MappingRuleFinding responseFinding =
        response.blockerFindings().stream()
            .filter(finding -> finding.code() == MappingFindingCode.MAPPING_UNKNOWN_TARGET)
            .findFirst()
            .orElseThrow();
    assertEquals("$.id", requestFinding.targetPath());
    assertEquals("$.id", responseFinding.targetPath());
    assertEquals("map-request", requestFinding.mappingIntentId());
    assertEquals("map-response", responseFinding.mappingIntentId());
    assertEquals("call-a", requestFinding.targetRef());
    assertEquals("call-b", responseFinding.targetRef());
    assertEquals(MappingPort.REQUEST, requestFinding.targetPort());
    assertEquals(MappingPort.REQUEST, responseFinding.targetPort());
  }

  private static RequirementBrief briefWithIntents(List<MappingIntent> intents) {
    return new RequirementBrief(
            "Orders",
            List.of(),
            List.of(),
            List.of(),
            List.of(),
            "Map OM output to Salesforce request",
            "ref",
            "draft",
            List.of(),
            List.of())
        .withMappingIntents(intents);
  }
}
