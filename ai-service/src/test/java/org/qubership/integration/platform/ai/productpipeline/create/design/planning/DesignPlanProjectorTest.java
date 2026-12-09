package org.qubership.integration.platform.ai.productpipeline.create.design.planning;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.ai.compiler.artifact.CompilationArtifacts.Kind;
import org.qubership.integration.platform.ai.compiler.pipeline.CompilerNodeExecutionMode;
import org.qubership.integration.platform.ai.productpipeline.artifact.CompilerRunPin;
import org.qubership.integration.platform.ai.productpipeline.artifact.ResolvedCompilerDag;
import org.qubership.integration.platform.ai.productpipeline.artifact.ResolvedCompilerNode;
import org.qubership.integration.platform.ai.productpipeline.create.design.model.DesignExecutionPlan;
import org.qubership.integration.platform.ai.productpipeline.create.design.model.DesignPlanContract;
import org.qubership.integration.platform.ai.productpipeline.create.design.model.DesignPlanContract.Claim;
import org.qubership.integration.platform.ai.productpipeline.create.design.model.DesignPlanContract.ClaimRole;
import org.qubership.integration.platform.ai.productpipeline.create.design.model.DesignPlanContract.Owner;
import org.qubership.integration.platform.ai.productpipeline.create.design.model.DesignPlanContract.OwnerKind;
import org.qubership.integration.platform.ai.productpipeline.create.design.model.DesignPlanContract.Step;
import org.qubership.integration.platform.ai.productpipeline.create.design.model.DesignPlanContract.TargetKind;
import org.qubership.integration.platform.ai.productpipeline.create.design.model.DesignPlanReport;
import org.qubership.integration.platform.ai.productpipeline.create.design.semantic.ChainSemanticRevision;
import org.qubership.integration.platform.ai.productpipeline.create.design.semantic.SemanticEntryPoint;
import org.qubership.integration.platform.ai.productpipeline.create.design.semantic.SemanticExecutionEdge;
import org.qubership.integration.platform.ai.productpipeline.create.design.semantic.SemanticFixtures;
import org.qubership.integration.platform.ai.productpipeline.create.design.semantic.SemanticNode;
import org.qubership.integration.platform.ai.productpipeline.create.design.semantic.SemanticProvenance;
import org.qubership.integration.platform.ai.qipknowledge.artifact.MappingIntent;
import org.qubership.integration.platform.ai.qipknowledge.artifact.MappingPort;
import org.qubership.integration.platform.ai.qipknowledge.artifact.RequirementBrief;
import org.qubership.integration.platform.ai.qipknowledge.artifact.RequirementServiceCall;
import org.qubership.integration.platform.ai.skill.workspace.SkillArtifactType;

class DesignPlanProjectorTest {

  private final DesignPlanProjector projector = new DesignPlanProjector();

  @Test
  void typedProjectionUsesOwnersClaimsAndDependenciesRegardlessOfSummaryWording() {
    ChainSemanticRevision revision = SemanticFixtures.linearOrders();
    CompilerRunPin pin = samplePin(revision, typedSampleDag());
    DesignPlanContract contract =
        new DesignPlanContract(
            DesignPlanCaptureAdapter.SCHEMA_VERSION,
            "plan-orders",
            revision.revisionId(),
            pin.subjectSha256(),
            "2024.4",
            List.of(
                typedStep(
                    "trigger",
                    "Resolve and connect the public endpoint",
                    "cip-http-trigger-endpoint-generator",
                    List.of(new Claim(TargetKind.ENTRY_POINT, "entry-1", ClaimRole.PRODUCER)),
                    List.of()),
                typedStep(
                    "call",
                    "Whatever wording the planner chooses",
                    "cip-service-call-generator",
                    List.of(new Claim(TargetKind.SERVICE_CALL, "call-1", ClaimRole.PRODUCER)),
                    List.of("trigger")),
                typedStep(
                    "structure",
                    "Resolve links",
                    "cip-structure-generator",
                    List.of(new Claim(TargetKind.SERVICE_CALL, "call-1", ClaimRole.REFERENCE)),
                    List.of("call")),
                typedStep(
                    "assemble",
                    "Build",
                    "cip-chain-assembler",
                    List.of(),
                    List.of("structure")),
                typedStep(
                    "validate",
                    "Check",
                    "cip-chain-validator",
                    List.of(),
                    List.of("assemble"))));
    DesignPlanReport report = new DesignPlanReportRenderer().render(contract);

    DesignExecutionPlan projected =
        projector.project(contract, report, revision, pin, typedBriefFrom(revision));

    assertEquals(List.of("trigger"), projected.steps().get(1).dependsOn());
    assertEquals(List.of("call"), projected.steps().get(2).dependsOn());
    assertEquals(
        List.of("cip-structure-generator"), projected.steps().get(2).owningSkillIds());
    assertEquals(contract.contractId(), projected.sourceContractId());
    assertEquals(report.contractHash(), projected.sourceContractHash());
  }

  @Test
  void typedContractAllowsRepeatedReferencesButRejectsRepeatedProducers() {
    ChainSemanticRevision revision = SemanticFixtures.linearOrders();
    CompilerRunPin pin = samplePin(revision, typedSampleDag());
    List<Step> steps =
        new ArrayList<>(
            List.of(
                typedStep(
                    "trigger",
                    "Trigger",
                    "cip-http-trigger-endpoint-generator",
                    List.of(new Claim(TargetKind.ENTRY_POINT, "entry-1", ClaimRole.PRODUCER)),
                    List.of()),
                typedStep(
                    "call-a",
                    "Call",
                    "cip-service-call-generator",
                    List.of(new Claim(TargetKind.SERVICE_CALL, "call-1", ClaimRole.PRODUCER)),
                    List.of("trigger")),
                typedStep(
                    "ref-a",
                    "Reference one",
                    "cip-structure-generator",
                    List.of(new Claim(TargetKind.SERVICE_CALL, "call-1", ClaimRole.REFERENCE)),
                    List.of("call-a")),
                typedStep(
                    "ref-b",
                    "Reference two",
                    "cip-structure-generator",
                    List.of(new Claim(TargetKind.SERVICE_CALL, "call-1", ClaimRole.REFERENCE)),
                    List.of("call-a")),
                typedStep(
                    "assemble",
                    "Assemble",
                    "cip-chain-assembler",
                    List.of(),
                    List.of("ref-b")),
                typedStep(
                    "validate",
                    "Validate",
                    "cip-chain-validator",
                    List.of(),
                    List.of("assemble"))));
    DesignPlanContract references =
        typedContract(revision, pin, "references", steps);
    DesignPlanContractValidator validator = new DesignPlanContractValidator();
    assertTrue(validator.findings(references, revision, typedBriefFrom(revision), pin).isEmpty());

    steps.add(
        typedStep(
            "call-b",
            "Duplicate call",
            "cip-service-call-generator",
            List.of(new Claim(TargetKind.SERVICE_CALL, "call-1", ClaimRole.PRODUCER)),
            List.of("trigger")));
    List<DesignPlanContractFinding> findings =
        validator.findings(
            typedContract(revision, pin, "duplicate", steps),
            revision,
            typedBriefFrom(revision),
            pin);
    assertTrue(
        findings.stream()
            .anyMatch(
                finding ->
                    finding.code()
                        == DesignPlanContractFinding.Code.DUPLICATE_TARGET_PRODUCER));
  }

  @Test
  void typedContractKeepsTwoOccurrencesOfTheSameCatalogOperationDistinct() {
    ChainSemanticRevision revision = twoCallsToTheSameOperation();
    RequirementBrief brief = typedBriefFrom(revision);
    CompilerRunPin pin = samplePin(revision, typedSampleDag());
    DesignPlanContract contract =
        typedContract(
            revision,
            pin,
            "same-operation",
            List.of(
                typedStep(
                    "trigger",
                    "Trigger",
                    "cip-http-trigger-endpoint-generator",
                    List.of(new Claim(TargetKind.ENTRY_POINT, "entry-1", ClaimRole.PRODUCER)),
                    List.of()),
                typedStep(
                    "call-primary",
                    "First occurrence",
                    "cip-service-call-generator",
                    List.of(
                        new Claim(
                            TargetKind.SERVICE_CALL, "create-primary", ClaimRole.PRODUCER)),
                    List.of("trigger")),
                typedStep(
                    "call-secondary",
                    "Second occurrence",
                    "cip-service-call-generator",
                    List.of(
                        new Claim(
                            TargetKind.SERVICE_CALL, "create-secondary", ClaimRole.PRODUCER)),
                    List.of("trigger")),
                typedStep(
                    "structure",
                    "Reference both occurrences",
                    "cip-structure-generator",
                    List.of(
                        new Claim(
                            TargetKind.SERVICE_CALL, "create-primary", ClaimRole.REFERENCE),
                        new Claim(
                            TargetKind.SERVICE_CALL, "create-secondary", ClaimRole.REFERENCE)),
                    List.of("call-primary", "call-secondary")),
                typedStep(
                    "assemble",
                    "Assemble",
                    "cip-chain-assembler",
                    List.of(),
                    List.of("structure")),
                typedStep(
                    "validate",
                    "Validate",
                    "cip-chain-validator",
                    List.of(),
                    List.of("assemble"))));

    assertTrue(new DesignPlanContractValidator().findings(contract, revision, brief, pin).isEmpty());
    DesignExecutionPlan projected =
        projector.project(
            contract, new DesignPlanReportRenderer().render(contract), revision, pin, brief);
    assertTrue(
        projected.steps().stream()
            .flatMap(step -> step.claims().stream())
            .anyMatch(
                claim ->
                    claim.role() == ClaimRole.PRODUCER
                        && claim.targetId().equals("create-primary")));
    assertTrue(
        projected.steps().stream()
            .flatMap(step -> step.claims().stream())
            .anyMatch(
                claim ->
                    claim.role() == ClaimRole.PRODUCER
                        && claim.targetId().equals("create-secondary")));
  }

  @Test
  void unresolvedServiceCallRequiresAnExactApiHubBindingProducer() {
    ChainSemanticRevision revision = SemanticFixtures.linearOrders();
    CompilerRunPin pin = samplePin(revision, typedSampleDag());
    RequirementBrief brief =
        typedBriefFrom(revision)
            .withServiceCalls(
                List.of(
                    new RequirementServiceCall(
                        "call-1", "fact-call", "Orders Service", "createOrder")));
    List<Step> requiredElements =
        List.of(
            typedStep(
                "trigger",
                "Trigger",
                "cip-http-trigger-endpoint-generator",
                List.of(new Claim(TargetKind.ENTRY_POINT, "entry-1", ClaimRole.PRODUCER)),
                List.of()),
            typedStep(
                "call",
                "Call",
                "cip-service-call-generator",
                List.of(new Claim(TargetKind.SERVICE_CALL, "call-1", ClaimRole.PRODUCER)),
                List.of("trigger")),
            typedStep(
                "structure",
                "Structure",
                "cip-structure-generator",
                List.of(),
                List.of("call")),
            typedStep(
                "assemble",
                "Assemble",
                "cip-chain-assembler",
                List.of(),
                List.of("structure")),
            typedStep(
                "validate",
                "Validate",
                "cip-chain-validator",
                List.of(),
                List.of("assemble")));
    DesignPlanContractValidator validator = new DesignPlanContractValidator();

    List<DesignPlanContractFinding> missing =
        validator.findings(
            typedContract(revision, pin, "missing-binding", requiredElements),
            revision,
            brief,
            pin);
    assertTrue(
        missing.stream()
            .anyMatch(
                finding ->
                    finding.code()
                            == DesignPlanContractFinding.Code.MISSING_TARGET_PRODUCER
                        && finding.targetKind() == TargetKind.CATALOG_BINDING));

    List<Step> withBinding = new ArrayList<>(requiredElements);
    withBinding.add(
        new Step(
            "binding",
            "Retrieve specification",
            new Owner(OwnerKind.APIHUB_TOOL, "get_rest_api_operations_specification"),
            List.of(new Claim(TargetKind.CATALOG_BINDING, "call-1", ClaimRole.PRODUCER)),
            List.of()));
    assertTrue(
        validator
            .findings(
                typedContract(revision, pin, "with-binding", withBinding),
                revision,
                brief,
                pin)
            .isEmpty());
  }

  @Test
  void rejectsTwoProducingStepsForOneOccurrenceWhileTheCatalogOperationMayRepeat() {
    ChainSemanticRevision revision = twoCallsToTheSameOperation();
    RequirementBrief brief = repeatedOperationBrief();
    String report =
        """
        1. Generate HTTP Trigger element (cip-trigger-generator)
        2. Generate Service Call element for Salesforce WFM.createTask (cip-service-call-generator serviceCallId=create-primary serviceCallRole=PRODUCER)
        3. Generate Service Call element for Salesforce WFM.createTask again (cip-service-call-generator serviceCallId=create-primary serviceCallRole=PRODUCER)
        4. Generate execution structure (cip-structure-generator)
        5. Assemble generated-chain.cip.yaml + scripts (cip-chain-assembler)
        6. Validate the assembled chain (cip-chain-validator)
        If you agree, reply **Agree** or **Execute plan** to proceed.
        """
            .trim();

    PlannerContractException error =
        assertThrows(
            PlannerContractException.class,
            () ->
                projector.project(
                    new DesignPlanReport("1", report), revision, samplePin(revision, sampleDag()), brief));

    assertTrue(error.getMessage().contains("create-primary"), error.getMessage());
    assertTrue(error.getMessage().contains("more than one producing step"), error.getMessage());
  }

  @Test
  void allowsTwoOccurrencesOfOneCatalogOperationAndRepeatedReferencesToOneOccurrence() {
    ChainSemanticRevision revision = twoCallsToTheSameOperation();
    String report =
        """
        1. Resolve catalog binding (cip-service-call-generator serviceCallId=create-primary serviceCallRole=REFERENCE)
        2. Generate HTTP Trigger element (cip-trigger-generator)
        3. Generate Service Call element (cip-service-call-generator serviceCallId=create-primary serviceCallRole=PRODUCER)
        4. Generate Service Call element (cip-service-call-generator serviceCallId=create-secondary serviceCallRole=PRODUCER)
        5. Connect create-primary to create-secondary (cip-structure-generator serviceCallId=create-primary serviceCallRole=REFERENCE)
        6. Generate execution structure (cip-structure-generator)
        7. Assemble generated-chain.cip.yaml + scripts (cip-chain-assembler)
        8. Validate the assembled chain (cip-chain-validator)
        If you agree, reply **Agree** or **Execute plan** to proceed.
        """
            .trim();

    DesignExecutionPlan plan =
        projector.project(
            new DesignPlanReport("1", report),
            revision,
            samplePin(revision, sampleDag()),
            repeatedOperationBrief());

    assertEquals("create-primary", plan.steps().get(0).serviceCallId());
    assertEquals("create-primary", plan.steps().get(2).serviceCallId());
    assertEquals("create-secondary", plan.steps().get(3).serviceCallId());
    assertEquals("create-primary", plan.steps().get(4).serviceCallId());
  }

  @Test
  void usesTheDeclaredServiceCallRoleInsteadOfPlannerProse() {
    ChainSemanticRevision revision = twoCallsToTheSameOperation();
    String report =
        """
        1. Inspect the existing catalog choice (cip-service-call-generator serviceCallId=create-primary serviceCallRole=REFERENCE)
        2. Generate HTTP Trigger element (cip-trigger-generator)
        3. Materialize the first occurrence (cip-service-call-generator serviceCallId=create-primary serviceCallRole=PRODUCER)
        4. Materialize the second occurrence (cip-service-call-generator serviceCallId=create-secondary serviceCallRole=PRODUCER)
        5. Wire the occurrences (cip-structure-generator serviceCallId=create-primary serviceCallRole=REFERENCE)
        6. Generate execution structure (cip-structure-generator)
        7. Assemble generated-chain.cip.yaml + scripts (cip-chain-assembler)
        8. Validate the assembled chain (cip-chain-validator)
        If you agree, reply **Agree** or **Execute plan** to proceed.
        """
            .trim();

    DesignExecutionPlan plan =
        projector.project(
            new DesignPlanReport("1", report),
            revision,
            samplePin(revision, sampleDag()),
            repeatedOperationBrief());

    assertEquals("create-primary", plan.steps().get(0).serviceCallId());
    assertEquals("create-primary", plan.steps().get(2).serviceCallId());
    assertEquals("create-secondary", plan.steps().get(3).serviceCallId());
  }

  @Test
  void rejectsUnknownOccurrenceOnAConnectionReference() {
    ChainSemanticRevision revision = twoCallsToTheSameOperation();
    String report =
        """
        1. Generate HTTP Trigger element (cip-trigger-generator)
        2. Generate Service Call element (cip-service-call-generator serviceCallId=create-primary serviceCallRole=PRODUCER)
        3. Generate Service Call element (cip-service-call-generator serviceCallId=create-secondary serviceCallRole=PRODUCER)
        4. Connect missing call (cip-structure-generator serviceCallId=create-ghost serviceCallRole=REFERENCE)
        5. Assemble generated-chain.cip.yaml + scripts (cip-chain-assembler)
        6. Validate the assembled chain (cip-chain-validator)
        If you agree, reply **Agree** or **Execute plan** to proceed.
        """
            .trim();

    PlannerContractException error =
        assertThrows(
            PlannerContractException.class,
            () ->
                projector.project(
                    new DesignPlanReport("1", report),
                    revision,
                    samplePin(revision, sampleDag()),
                    repeatedOperationBrief()));

    assertTrue(error.getMessage().contains("unknown serviceCallId: create-ghost"));
  }

  @Test
  void canonicalizesParticipantNamesFromTheOccurrenceContract() {
    ChainSemanticRevision revision = twoDistinctCalls();
    RequirementBrief brief = distinctCallBrief();
    String report =
        """
        1. Generate HTTP Trigger element (cip-trigger-generator)
        2. Generate Service Call element for OM.createTask (cip-service-call-generator serviceCallId=create-task serviceCallRole=PRODUCER)
        3. Generate Service Call element for Salesforce.onTaskResult (cip-service-call-generator serviceCallId=task-result serviceCallRole=PRODUCER)
        4. Generate execution structure (cip-structure-generator)
        5. Assemble generated-chain.cip.yaml + scripts (cip-chain-assembler)
        6. Validate the assembled chain (cip-chain-validator)
        If you agree, reply **Agree** or **Execute plan** to proceed.
        """
            .trim();

    DesignExecutionPlan plan =
        projector.project(
            new DesignPlanReport("1", report), revision, samplePin(revision, sampleDag()), brief);

    assertTrue(plan.steps().get(1).reportText().contains("Salesforce WFM.createTask"));
    assertTrue(plan.steps().get(2).reportText().contains("OM.onTaskResult"));
    assertEquals(List.of("Salesforce WFM"), plan.steps().get(1).participantRefs());
    assertEquals(List.of("OM"), plan.steps().get(2).participantRefs());
  }

  @Test
  void requiresOccurrenceIdsWhenMoreThanOneServiceCallIsPlanned() {
    ChainSemanticRevision revision = twoCallsToTheSameOperation();
    String report =
        """
        1. Generate HTTP Trigger element (cip-trigger-generator)
        2. Generate Service Call element (cip-service-call-generator)
        3. Generate Service Call element (cip-service-call-generator)
        4. Generate execution structure (cip-structure-generator)
        5. Assemble generated-chain.cip.yaml + scripts (cip-chain-assembler)
        6. Validate the assembled chain (cip-chain-validator)
        If you agree, reply **Agree** or **Execute plan** to proceed.
        """
            .trim();

    PlannerContractException error =
        assertThrows(
            PlannerContractException.class,
            () ->
                projector.project(
                    new DesignPlanReport("1", report),
                    revision,
                    samplePin(revision, sampleDag()),
                    repeatedOperationBrief()));

    assertTrue(error.getMessage().contains("missing serviceCallId=<id>"), error.getMessage());
  }

  @Test
  void rejectsErrorHandlingThatIsAbsentFromTheSemanticTopology() {
    ChainSemanticRevision revision = SemanticFixtures.linearOrders();
    ResolvedCompilerDag base = sampleDag();
    List<ResolvedCompilerNode> nodes = new ArrayList<>(base.nodes());
    nodes.add(
        node(
            "cip-error-handling-generator",
            List.of(SkillArtifactType.GRAPH_PATCH.name()),
            List.of(SkillArtifactType.GRAPH_PATCH.name()),
            List.of("cip-service-call-generator"),
            5));
    ResolvedCompilerDag dag = new ResolvedCompilerDag(nodes, base.dependencies(), "dag-with-error");
    String report =
        """
        1. Generate HTTP Trigger element (cip-trigger-generator)
        2. Generate Service Call element (cip-service-call-generator)
        3. Generate try/catch/finally error handling (cip-error-handling-generator)
        4. Generate execution structure (cip-structure-generator)
        5. Assemble generated-chain.cip.yaml + scripts (cip-chain-assembler)
        6. Validate the assembled chain (cip-chain-validator)
        If you agree, reply **Agree** or **Execute plan** to proceed.
        """
            .trim();

    PlannerContractException error =
        assertThrows(
            PlannerContractException.class,
            () ->
                projector.project(
                    new DesignPlanReport("1", report), revision, samplePin(revision, dag)));

    assertTrue(error.getMessage().contains("missing regionId=<id>"), error.getMessage());
  }

  @Test
  void projectsCatalogDerivedDependenciesInReportOrder() {
    String reportMarkdown = validReport();
    DesignPlanReport report = new DesignPlanReport("1", reportMarkdown);
    ChainSemanticRevision revision = SemanticFixtures.linearOrders();
    ResolvedCompilerDag dag = sampleDag();

    DesignExecutionPlan projected =
        projector.project(
            report,
            revision,
            samplePin(
                revision,
                dag,
                Map.of("cip-design-planner", "skill-hash"),
                Map.of("cip-design-planner", "addon-hash")));

    List<List<String>> expectedCatalogDependencies =
        List.of(
            List.of(),
            List.of(),
            List.of("step-2-search_rest_api_operations"),
            List.of("step-3-get_rest_api_operations_specification"),
            List.of(),
            List.of("step-5-cip-trigger-generator"),
            List.of("step-5-cip-trigger-generator", "step-6-cip-service-call-generator"),
            List.of("step-7-cip-structure-generator"),
            List.of("step-7-cip-structure-generator"),
            List.of("step-9-cip-chain-assembler"));

    assertEquals(expectedCatalogDependencies.size(), projected.steps().size());
    for (int i = 0; i < expectedCatalogDependencies.size(); i++) {
      assertEquals(
          expectedCatalogDependencies.get(i),
          projected.steps().get(i).dependsOn(),
          "dependsOn mismatch at step " + (i + 1));
    }
    assertEquals(
        "Analyze requirements and name chain Orders"
            + " (cip-requirement-analyzer + cip-naming-generator)",
        projected.steps().getFirst().reportText());
    assertEquals("2024.4", projected.apiRelease());
    assertEquals("CATALOG_FIRST_V1", projected.bindingResolutionPolicy());
  }

  @Test
  void passThroughMappingsDoNotRequireScriptSteps() {
    String reportWithoutScripts =
        """
        1. Analyze requirements and name chain Orders (cip-requirement-analyzer + cip-naming-generator)
        2. Find API Orders API for Orders Service in APIHub for version 2024.4 (APIHub MCP search_rest_api_operations)
        3. Get API operation specification Orders API for Orders Service in APIHub (APIHub MCP get_rest_api_operations_specification)
        4. Resolve External integration target Orders Service from the retrieved spec (binding for cip-service-call-generator)
        5. Generate HTTP Trigger element with interface Orders API (cip-trigger-generator)
        6. Generate Service Call element for Orders Service.createOrder bound to the retrieved spec (cip-service-call-generator)
        7. Generate execution structure and element ordering (cip-structure-generator)
        8. Connect steps trigger → service-call in the execution structure (cip-structure-generator)
        9. Assemble generated-chain.cip.yaml + scripts (cip-chain-assembler)
        10. Validate the assembled chain (cip-chain-validator)
        If you agree, reply **Agree** or **Execute plan** to proceed.
        """
            .trim();

    DesignExecutionPlan projected =
        projector.project(
            new DesignPlanReport("1", reportWithoutScripts),
            SemanticFixtures.linearOrders(),
            samplePin(SemanticFixtures.linearOrders(), sampleDag()));

    assertEquals(10, projected.steps().size());
  }

  @Test
  void emptyMappingsDoNotRequireInitializationConvertOrResponseScripts() {
    String reportWithoutStageScripts =
        """
        1. Analyze requirements and name chain Orders (cip-requirement-analyzer + cip-naming-generator)
        2. Generate HTTP Trigger element with interface Orders API (cip-trigger-generator)
        3. Generate Service Call element for Orders Service.createOrder (cip-service-call-generator)
        4. Generate execution structure and element ordering (cip-structure-generator)
        5. Assemble generated-chain.cip.yaml + scripts (cip-chain-assembler)
        6. Validate the assembled chain (cip-chain-validator)
        If you agree, reply **Agree** or **Execute plan** to proceed.
        """
            .trim();

    DesignExecutionPlan projected =
        projector.project(
            new DesignPlanReport("1", reportWithoutStageScripts),
            SemanticFixtures.linearOrders(),
            samplePin(SemanticFixtures.linearOrders(), sampleDag()));

    assertEquals(6, projected.steps().size());
  }

  @Test
  void rejectsUnknownOwningSkill() {
    String report =
        """
        1. Generate HTTP Trigger element (cip-trigger-generator)
        2. Generate Mystery element (cip-unknown-generator)
        3. Assemble generated-chain.cip.yaml + scripts (cip-chain-assembler)
        4. Validate the assembled chain (cip-chain-validator)
        If you agree, reply **Agree** or **Execute plan** to proceed.
        """
            .trim();

    PlannerContractException ex =
        assertThrows(
            PlannerContractException.class,
            () ->
                projector.project(
                    new DesignPlanReport("1", report),
                    SemanticFixtures.linearOrders(),
                    samplePin(SemanticFixtures.linearOrders(), sampleDag())));
    assertTrue(ex.getMessage().contains("unknown skill"));
  }

  @Test
  void rewritesChainValidatorOntoPinnedValidationProducers() {
    ResolvedCompilerDag dagWithoutChainValidator =
        new ResolvedCompilerDag(
            List.of(
                node(
                    "cip-requirement-analyzer",
                    List.of(SkillArtifactType.RAW_USER_REQUEST.name()),
                    List.of(SkillArtifactType.REQUIREMENT_BRIEF.name()),
                    List.of(),
                    0),
                node(
                    "cip-naming-generator",
                    List.of(SkillArtifactType.REQUIREMENT_BRIEF.name()),
                    List.of(SkillArtifactType.NAMING_MANIFEST.name()),
                    List.of("cip-requirement-analyzer"),
                    1),
                node(
                    "cip-trigger-generator",
                    List.of(SkillArtifactType.REQUIREMENT_BRIEF.name()),
                    List.of(SkillArtifactType.CONFIGURED_TRIGGER_SET.name()),
                    List.of(),
                    2),
                node(
                    "cip-service-call-generator",
                    List.of(SkillArtifactType.CONFIGURED_TRIGGER_SET.name()),
                    List.of(SkillArtifactType.GRAPH_PATCH.name()),
                    List.of("cip-trigger-generator"),
                    3),
                node(
                    "cip-script-generator",
                    List.of(SkillArtifactType.GRAPH_PATCH.name()),
                    List.of(SkillArtifactType.GRAPH_PATCH.name()),
                    List.of("cip-service-call-generator"),
                    4),
                node(
                    "cip-structure-generator",
                    List.of(SkillArtifactType.CONFIGURED_TRIGGER_SET.name()),
                    List.of(SkillArtifactType.CHAIN_STRUCTURE.name()),
                    List.of(
                        "cip-trigger-generator",
                        "cip-service-call-generator",
                        "cip-script-generator"),
                    5),
                node(
                    "cip-chain-assembler",
                    List.of(SkillArtifactType.CHAIN_STRUCTURE.name()),
                    List.of(SkillArtifactType.GRAPH_ASSEMBLY_RESULT.name()),
                    List.of("cip-structure-generator"),
                    6),
                validationNode("cip-configuration-validator", 7),
                validationNode("cip-element-validator", 8),
                validationNode("cip-quality-validator", 9),
                validationNode("cip-security-validator", 10),
                validationNode("cip-structural-validator", 11)),
            List.of(),
            "dag-without-chain-validator");

    DesignExecutionPlan projected =
        projector.project(
            new DesignPlanReport("1", validReport()),
            SemanticFixtures.linearOrders(),
            samplePin(SemanticFixtures.linearOrders(), dagWithoutChainValidator));

    DesignExecutionPlan.Step validateStep = projected.steps().getLast();
    assertEquals(
        List.of(
            "cip-configuration-validator",
            "cip-element-validator",
            "cip-quality-validator",
            "cip-security-validator",
            "cip-structural-validator"),
        validateStep.owningSkillIds());
    assertTrue(
        validateStep
            .producedArtifactTypes()
            .contains(SkillArtifactType.COMPILER_VALIDATION_BUNDLE.name()));
    assertEquals(List.of("step-9-cip-chain-assembler"), validateStep.dependsOn());
  }

  @Test
  void stillRejectsChainValidatorWhenNoPinnedValidationProducers() {
    ResolvedCompilerDag dagWithoutValidators =
        new ResolvedCompilerDag(
            List.of(
                node(
                    "cip-trigger-generator",
                    List.of(SkillArtifactType.REQUIREMENT_BRIEF.name()),
                    List.of(SkillArtifactType.CONFIGURED_TRIGGER_SET.name()),
                    List.of(),
                    0),
                node(
                    "cip-service-call-generator",
                    List.of(SkillArtifactType.CONFIGURED_TRIGGER_SET.name()),
                    List.of(SkillArtifactType.GRAPH_PATCH.name()),
                    List.of("cip-trigger-generator"),
                    1),
                node(
                    "cip-script-generator",
                    List.of(SkillArtifactType.GRAPH_PATCH.name()),
                    List.of(SkillArtifactType.GRAPH_PATCH.name()),
                    List.of("cip-service-call-generator"),
                    2),
                node(
                    "cip-chain-assembler",
                    List.of(SkillArtifactType.GRAPH_PATCH.name()),
                    List.of(SkillArtifactType.GRAPH_ASSEMBLY_RESULT.name()),
                    List.of("cip-service-call-generator"),
                    3)),
            List.of(),
            "dag-no-validators");

    String report =
        """
        1. Generate HTTP Trigger element (cip-trigger-generator)
        2. Generate Service Call element for Orders Service.createOrder (cip-service-call-generator)
        3. Generate Script element for Initialization (cip-script-generator)
        4. Generate Script element for Response (cip-script-generator)
        5. Assemble generated-chain.cip.yaml + scripts (cip-chain-assembler)
        6. Validate the assembled chain (cip-chain-validator)
        If you agree, reply **Agree** or **Execute plan** to proceed.
        """
            .trim();

    PlannerContractException ex =
        assertThrows(
            PlannerContractException.class,
            () ->
                projector.project(
                    new DesignPlanReport("1", report),
                    SemanticFixtures.linearOrders(),
                    samplePin(SemanticFixtures.linearOrders(), dagWithoutValidators)));
    assertTrue(ex.getMessage().contains("unknown skill"));
    assertTrue(ex.getMessage().contains("cip-chain-validator"));
  }

  @Test
  void rejectsMissingTriggerCoverage() {
    String report =
        """
        1. Analyze requirements and name chain Orders (cip-requirement-analyzer + cip-naming-generator)
        2. Generate Service Call element for Orders Service.createOrder (cip-service-call-generator)
        3. Assemble generated-chain.cip.yaml + scripts (cip-chain-assembler)
        4. Validate the assembled chain (cip-chain-validator)
        If you agree, reply **Agree** or **Execute plan** to proceed.
        """
            .trim();

    PlannerContractException ex =
        assertThrows(
            PlannerContractException.class,
            () ->
                projector.project(
                    new DesignPlanReport("1", report),
                    SemanticFixtures.linearOrders(),
                    samplePin(SemanticFixtures.linearOrders(), sampleDag())));
    assertTrue(ex.getMessage().contains("trigger"));
  }

  @Test
  void rejectsTriggerSubstringWithoutTriggerSkill() {
    String report =
        """
        1. Analyze requirements and name chain Orders (cip-requirement-analyzer + cip-naming-generator)
        2. Generate Service Call element for Orders Service.createOrder (cip-service-call-generator)
        3. Generate Script element for Initialization (cip-script-generator)
        4. Generate Script element for Response (cip-script-generator)
        5. Generate execution structure and element ordering (cip-structure-generator)
        6. Connect steps trigger → service-call in the execution structure (cip-structure-generator)
        7. Assemble generated-chain.cip.yaml + scripts (cip-chain-assembler)
        8. Validate the assembled chain (cip-chain-validator)
        If you agree, reply **Agree** or **Execute plan** to proceed.
        """
            .trim();

    PlannerContractException ex =
        assertThrows(
            PlannerContractException.class,
            () ->
                projector.project(
                    new DesignPlanReport("1", report),
                    SemanticFixtures.linearOrders(),
                    samplePin(SemanticFixtures.linearOrders(), sampleDag())));
    assertTrue(ex.getMessage().contains("trigger coverage"));
    assertTrue(ex.getMessage().contains("entry-point producer skill"));
  }

  @Test
  void twoIntentsNeedTwoNamedSteps() {
    ChainSemanticRevision revision = SemanticFixtures.linearOrdersWithTwoIdentityMappings();
    String report =
        """
        1. Generate HTTP Trigger element (cip-trigger-generator)
        2. Generate Service Call element (cip-service-call-generator)
        3. Encode mapping map-a (cip-transformation-generator mappingIntentId=map-a)
        4. Encode mapping map-b (cip-transformation-generator mappingIntentId=map-b)
        5. Generate execution structure (cip-structure-generator)
        6. Assemble generated-chain.cip.yaml + scripts (cip-chain-assembler)
        7. Validate the assembled chain (cip-chain-validator)
        If you agree, reply **Agree** or **Execute plan** to proceed.
        """
            .trim();
    DesignExecutionPlan projected =
        projector.project(new DesignPlanReport("1", report), revision, pin(revision), briefFrom(revision));
    assertEquals("map-a", projected.steps().get(2).mappingIntentId());
    assertEquals("map-b", projected.steps().get(3).mappingIntentId());
  }

  @Test
  void bindsMappingStepsFromBriefWhenRevisionStoresSitesOnly() {
    ChainSemanticRevision withBodies = SemanticFixtures.linearOrdersWithMapping();
    ChainSemanticRevision revision = SemanticFixtures.withoutMappingBodies(withBodies);
    RequirementBrief brief =
        new RequirementBrief("Orders", List.of(), List.of(), List.of(), List.of(), "summary")
            .withMappingIntents(withBodies.mappingIntents());
    String report =
        """
        1. Generate HTTP Trigger element (cip-trigger-generator)
        2. Generate Service Call element (cip-service-call-generator)
        3. Encode mapping map-init (cip-transformation-generator mappingIntentId=map-init)
        4. Generate execution structure (cip-structure-generator)
        5. Assemble generated-chain.cip.yaml + scripts (cip-chain-assembler)
        6. Validate the assembled chain (cip-chain-validator)
        If you agree, reply **Agree** or **Execute plan** to proceed.
        """
            .trim();

    DesignExecutionPlan projected =
        projector.project(new DesignPlanReport("1", report), revision, pin(revision), brief);

    assertTrue(revision.mappingIntents().isEmpty());
    assertEquals("map-init", projected.steps().get(2).mappingIntentId());
  }

  @Test
  void unnamedMappingStepsBindInRevisionOrder() {
    ChainSemanticRevision revision = SemanticFixtures.linearOrdersWithTwoIdentityMappings();
    String report =
        """
        1. Generate HTTP Trigger element (cip-trigger-generator)
        2. Generate Service Call element (cip-service-call-generator)
        3. Encode request mapping (cip-transformation-generator)
        4. Encode response mapping (cip-transformation-generator)
        5. Generate execution structure (cip-structure-generator)
        6. Assemble generated-chain.cip.yaml + scripts (cip-chain-assembler)
        7. Validate the assembled chain (cip-chain-validator)
        If you agree, reply **Agree** or **Execute plan** to proceed.
        """
            .trim();
    DesignExecutionPlan projected =
        projector.project(new DesignPlanReport("1", report), revision, pin(revision), briefFrom(revision));
    assertEquals("map-a", projected.steps().get(2).mappingIntentId());
    assertEquals("map-b", projected.steps().get(3).mappingIntentId());
  }

  @Test
  void extraUnnamedMappingStepIsDroppedAfterBinding() {
    ChainSemanticRevision revision = SemanticFixtures.linearOrdersWithTwoIdentityMappings();
    String report =
        """
        1. Generate HTTP Trigger element (cip-trigger-generator)
        2. Generate Service Call element (cip-service-call-generator)
        3. Encode request mapping (cip-transformation-generator)
        4. Encode response mapping (cip-transformation-generator)
        5. Encode leftover mapping (cip-script-generator)
        6. Generate execution structure (cip-structure-generator)
        7. Assemble generated-chain.cip.yaml + scripts (cip-chain-assembler)
        8. Validate the assembled chain (cip-chain-validator)
        If you agree, reply **Agree** or **Execute plan** to proceed.
        """
            .trim();
    DesignExecutionPlan projected =
        projector.project(new DesignPlanReport("1", report), revision, pin(revision), briefFrom(revision));
    List<String> mappingIds =
        projected.steps().stream()
            .map(DesignExecutionPlan.Step::mappingIntentId)
            .filter(id -> id != null && !id.isBlank())
            .toList();
    assertEquals(List.of("map-a", "map-b"), mappingIds);
  }

  @Test
  void extraNamedMappingStepForUnknownIntentIsDropped() {
    ChainSemanticRevision revision = SemanticFixtures.linearOrdersWithTwoIdentityMappings();
    String report =
        """
        1. Generate HTTP Trigger element (cip-trigger-generator)
        2. Generate Service Call element (cip-service-call-generator)
        3. Encode mapping map-a (cip-transformation-generator mappingIntentId=map-a)
        4. Encode mapping map-b (cip-transformation-generator mappingIntentId=map-b)
        5. Encode process-instance-to-process-id mapping (cip-script-generator mappingIntentId=process-instance-to-process-id)
        6. Generate execution structure (cip-structure-generator)
        7. Assemble generated-chain.cip.yaml + scripts (cip-chain-assembler)
        8. Validate the assembled chain (cip-chain-validator)
        If you agree, reply **Agree** or **Execute plan** to proceed.
        """
            .trim();
    DesignExecutionPlan projected =
        projector.project(new DesignPlanReport("1", report), revision, pin(revision), briefFrom(revision));
    List<String> mappingIds =
        projected.steps().stream()
            .map(DesignExecutionPlan.Step::mappingIntentId)
            .filter(id -> id != null && !id.isBlank())
            .toList();
    assertEquals(List.of("map-a", "map-b"), mappingIds);
  }

  @Test
  void oneSharedScriptStepFails() {
    ChainSemanticRevision revision = SemanticFixtures.linearOrdersWithTwoIdentityMappings();
    String reportWithOneScriptStep =
        """
        1. Generate HTTP Trigger element (cip-trigger-generator)
        2. Generate Service Call element (cip-service-call-generator)
        3. Encode mapping map-a (cip-transformation-generator mappingIntentId=map-a)
        4. Generate execution structure (cip-structure-generator)
        5. Assemble generated-chain.cip.yaml + scripts (cip-chain-assembler)
        6. Validate the assembled chain (cip-chain-validator)
        If you agree, reply **Agree** or **Execute plan** to proceed.
        """
            .trim();
    assertThrows(
        PlannerContractException.class,
        () ->
            projector.project(
                new DesignPlanReport("1", reportWithOneScriptStep), revision, pin(revision), briefFrom(revision)));
  }

  @Test
  void skillMustMatchMechanism() {
    ChainSemanticRevision revision = SemanticFixtures.linearOrdersWithMapping();
    String report =
        """
        1. Generate HTTP Trigger element (cip-trigger-generator)
        2. Generate Service Call element (cip-service-call-generator)
        3. Encode mapping map-init (cip-script-generator mappingIntentId=map-init)
        4. Generate execution structure (cip-structure-generator)
        5. Assemble generated-chain.cip.yaml + scripts (cip-chain-assembler)
        6. Validate the assembled chain (cip-chain-validator)
        If you agree, reply **Agree** or **Execute plan** to proceed.
        """
            .trim();
    PlannerContractException thrown =
        assertThrows(
            PlannerContractException.class,
            () -> projector.project(
                new DesignPlanReport("1", report), revision, pin(revision), briefFrom(revision)));

    assertTrue(thrown.getMessage().contains("requires cip-transformation-generator"), thrown.getMessage());
  }

  @Test
  void rejectsDuplicateCoverageOfOneMappingIntent() {
    ChainSemanticRevision revision = SemanticFixtures.linearOrdersWithMapping();
    String report =
        """
        1. Generate HTTP Trigger element (cip-trigger-generator)
        2. Generate Service Call element (cip-service-call-generator)
        3. Encode mapping map-init (cip-transformation-generator mappingIntentId=map-init)
        4. Encode mapping map-init (cip-transformation-generator mappingIntentId=map-init)
        5. Generate execution structure (cip-structure-generator)
        6. Assemble generated-chain.cip.yaml + scripts (cip-chain-assembler)
        7. Validate the assembled chain (cip-chain-validator)
        If you agree, reply **Agree** or **Execute plan** to proceed.
        """
            .trim();

    PlannerContractException thrown =
        assertThrows(
            PlannerContractException.class,
            () -> projector.project(new DesignPlanReport("1", report), revision, pin(revision), briefFrom(revision)));

    assertTrue(thrown.getMessage().contains("appears more than once"), thrown.getMessage());
    assertTrue(thrown.getMessage().contains("map-init"), thrown.getMessage());
  }

  @Test
  void keepsTransformationGeneratorForNonMappingSteps() {
    ChainSemanticRevision revision = SemanticFixtures.linearOrders();
    String report =
        """
        1. Generate HTTP Trigger element (cip-trigger-generator)
        2. Generate Service Call element (cip-service-call-generator)
        3. Configure header modification (cip-transformation-generator)
        4. Generate execution structure (cip-structure-generator)
        5. Assemble generated-chain.cip.yaml + scripts (cip-chain-assembler)
        6. Validate the assembled chain (cip-chain-validator)
        If you agree, reply **Agree** or **Execute plan** to proceed.
        """
            .trim();

    DesignExecutionPlan projected =
        projector.project(new DesignPlanReport("1", report), revision, pin(revision), briefFrom(revision));

    assertTrue(
        projected.steps().stream()
            .anyMatch(step -> step.owningSkillIds().contains("cip-transformation-generator")));
  }

  @Test
  void extraMappingStepWithoutIdIsDroppedOnPassThroughRevision() {
    ChainSemanticRevision revision = SemanticFixtures.linearOrders();
    String report =
        """
        1. Generate HTTP Trigger element (cip-trigger-generator)
        2. Generate Service Call element (cip-service-call-generator)
        3. Generate Script element for Initialization (cip-script-generator)
        4. Generate execution structure (cip-structure-generator)
        5. Assemble generated-chain.cip.yaml + scripts (cip-chain-assembler)
        6. Validate the assembled chain (cip-chain-validator)
        If you agree, reply **Agree** or **Execute plan** to proceed.
        """
            .trim();
    DesignExecutionPlan projected =
        projector.project(new DesignPlanReport("1", report), revision, pin(revision), briefFrom(revision));
    assertTrue(
        projected.steps().stream()
            .noneMatch(step -> step.owningSkillIds().contains("cip-script-generator")));
  }

  @Test
  void unqualifiedBehaviorDoesNotBecomeScriptGenerationWork() {
    ChainSemanticRevision revision = SemanticFixtures.linearOrdersWithCompleteTask();
    String report =
        """
        1. Generate HTTP Trigger element (cip-trigger-generator)
        2. Generate Service Call element (cip-service-call-generator)
        3. Generate Script element for completeTask (cip-script-generator)
        4. Generate execution structure (cip-structure-generator)
        5. Assemble generated-chain.cip.yaml + scripts (cip-chain-assembler)
        6. Validate the assembled chain (cip-chain-validator)
        If you agree, reply **Agree** or **Execute plan** to proceed.
        """
            .trim();
    var projected = projector.project(new DesignPlanReport("1", report), revision, pin(revision), briefFrom(revision));
    assertEquals(List.of(), projected.steps().stream()
        .filter(step -> step.owningSkillIds().contains("cip-script-generator")).toList());
  }

  @Test
  void suppliedOnlyScriptDoesNotRequireAScriptGenerator() {
    ChainSemanticRevision revision = SemanticFixtures.linearOrdersWithCompleteTask();
    String report =
        """
        1. Generate HTTP Trigger element (cip-trigger-generator)
        2. Generate Service Call element (cip-service-call-generator)
        3. Generate execution structure (cip-structure-generator)
        4. Assemble generated-chain.cip.yaml + scripts (cip-chain-assembler)
        5. Validate the assembled chain (cip-chain-validator)
        If you agree, reply **Agree** or **Execute plan** to proceed.
        """
            .trim();
    var brief = briefFrom(revision).withFacts(List.of(
        org.qubership.integration.platform.ai.plan.mapping.ScriptAuthorityTestFixtures.suppliedFact(
            SemanticFixtures.COMPLETE_TASK_NODE_ID, "  return 1\n")));
    var projected = projector.project(new DesignPlanReport("1", report), revision, pin(revision), brief);
    assertEquals(List.of(), projected.steps().stream()
        .filter(step -> step.owningSkillIds().contains("cip-script-generator")).toList());
  }

  @Test
  void suppliedScriptOwningAMappingSiteDoesNotRequireAGenerator() {
    var revision = SemanticFixtures.revision(List.of(SemanticFixtures.entry("http-in", "trigger-http")));
    var brief = briefFrom(revision).withFacts(List.of(
        org.qubership.integration.platform.ai.plan.mapping.ScriptAuthorityTestFixtures
            .suppliedFact("op-shared", "  return 1\n")));
    String report = """
        1. Generate HTTP Trigger element (cip-trigger-generator)
        2. Generate Service Call element (cip-service-call-generator)
        3. Generate execution structure (cip-structure-generator)
        4. Assemble generated-chain.cip.yaml + scripts (cip-chain-assembler)
        5. Validate the assembled chain (cip-chain-validator)
        If you agree, reply **Agree** or **Execute plan** to proceed.
        """;
    var projected = projector.project(new DesignPlanReport("1", report), revision, pin(revision), brief);
    assertEquals(List.of(), projected.steps().stream()
        .filter(step -> step.owningSkillIds().contains("cip-script-generator")).toList());
  }

  @Test
  void mixedOwnerStepKeepsServiceCallWhenPassThroughDropsScript() {
    ChainSemanticRevision revision = SemanticFixtures.linearOrders();
    String report =
        """
        1. Generate HTTP Trigger element (cip-trigger-generator)
        2. Generate Service Call and mapping (cip-service-call-generator + cip-script-generator)
        3. Generate execution structure (cip-structure-generator)
        4. Assemble generated-chain.cip.yaml + scripts (cip-chain-assembler)
        5. Validate the assembled chain (cip-chain-validator)
        If you agree, reply **Agree** or **Execute plan** to proceed.
        """
            .trim();
    DesignExecutionPlan projected =
        projector.project(new DesignPlanReport("1", report), revision, pin(revision), briefFrom(revision));
    DesignExecutionPlan.Step mixed =
        projected.steps().stream()
            .filter(step -> step.owningSkillIds().contains("cip-service-call-generator"))
            .findFirst()
            .orElseThrow();
    assertFalse(mixed.owningSkillIds().contains("cip-script-generator"));
  }

  @Test
  void emptyMechanismSelectFails() {
    ChainSemanticRevision revision =
        SemanticFixtures.linear(
            "Orders",
            "revision-orders",
            "trigger-http",
            "node-call",
            "call-1",
            "createOrder",
            "Orders API",
            List.of(
                new MappingIntent(
                    "map-init",
                    "edge-1",
                    MappingPort.OUTPUT,
                    "edge-1",
                    MappingPort.REQUEST,
                    List.of())),
            List.of());
    String report =
        """
        1. Generate HTTP Trigger element (cip-trigger-generator)
        2. Generate Service Call element (cip-service-call-generator)
        3. Encode mapping map-init (cip-transformation-generator mappingIntentId=map-init)
        4. Generate execution structure (cip-structure-generator)
        5. Assemble generated-chain.cip.yaml + scripts (cip-chain-assembler)
        6. Validate the assembled chain (cip-chain-validator)
        If you agree, reply **Agree** or **Execute plan** to proceed.
        """
            .trim();
    assertThrows(
        PlannerContractException.class,
        () -> projector.project(new DesignPlanReport("1", report), revision, pin(revision), briefFrom(revision)));
  }

  @Test
  void rejectsMissingScriptMappingCoverage() {
    String report =
        """
        1. Analyze requirements and name chain Orders (cip-requirement-analyzer + cip-naming-generator)
        2. Generate HTTP Trigger element with interface Orders API (cip-trigger-generator)
        3. Generate Service Call element for Orders Service.createOrder (cip-service-call-generator)
        4. Assemble generated-chain.cip.yaml + scripts (cip-chain-assembler)
        5. Validate the assembled chain (cip-chain-validator)
        If you agree, reply **Agree** or **Execute plan** to proceed.
        """
            .trim();

    PlannerContractException ex =
        assertThrows(
            PlannerContractException.class,
            () ->
                projector.project(
                    new DesignPlanReport("1", report),
                    SemanticFixtures.linearOrdersWithMapping(),
                    samplePin(SemanticFixtures.linearOrdersWithMapping(), sampleDag()),
                    briefFrom(SemanticFixtures.linearOrdersWithMapping())));
    assertTrue(ex.getMessage().contains("script"));
  }

  @Test
  void acceptsCatalogSystemNameThatIsNotASemanticIdentity() {
    ChainSemanticRevision revision =
        SemanticFixtures.linear(
            "HealthProxy",
            "revision-health-proxy",
            "trigger-http",
            "node-call",
            "call-inventory",
            "getInventory",
            "/health-proxy",
            List.of(),
            List.of());
    String report =
        """
        1. Analyze requirements and name chain HealthProxy (cip-requirement-analyzer + cip-naming-generator)
        2. Generate HTTP Trigger element with interface HTTP (cip-trigger-generator)
        3. Generate Service Call element for Petstore Ext.getInventory (cip-service-call-generator)
        4. Generate execution structure and element ordering (cip-structure-generator)
        5. Assemble generated-chain.cip.yaml + scripts (cip-chain-assembler)
        6. Validate the assembled chain (cip-chain-validator)
        If you agree, reply **Agree** or **Execute plan** to proceed.
        """
            .trim();

    DesignExecutionPlan projected =
        projector.project(
            new DesignPlanReport("1", report), revision, samplePin(revision, sampleDag()));

    assertEquals(6, projected.steps().size());
    for (DesignExecutionPlan.Step step : projected.steps()) {
      assertTrue(step.participantRefs().isEmpty(), step.stepId());
    }
  }

  @Test
  void rejectsCatalogCycles() {
    ResolvedCompilerDag cyclic =
        new ResolvedCompilerDag(
            List.of(
                node(
                    "cip-trigger-generator",
                    List.of(SkillArtifactType.REQUIREMENT_BRIEF.name()),
                    List.of(SkillArtifactType.CONFIGURED_TRIGGER_SET.name()),
                    List.of("cip-service-call-generator"),
                    0),
                node(
                    "cip-service-call-generator",
                    List.of(SkillArtifactType.CONFIGURED_TRIGGER_SET.name()),
                    List.of(SkillArtifactType.GRAPH_PATCH.name()),
                    List.of("cip-trigger-generator"),
                    1),
                node(
                    "cip-script-generator",
                    List.of(SkillArtifactType.GRAPH_PATCH.name()),
                    List.of(SkillArtifactType.GRAPH_PATCH.name()),
                    List.of("cip-service-call-generator"),
                    2),
                node(
                    "cip-chain-assembler",
                    List.of(SkillArtifactType.GRAPH_PATCH.name()),
                    List.of(SkillArtifactType.GRAPH_ASSEMBLY_RESULT.name()),
                    List.of("cip-service-call-generator"),
                    3),
                node(
                    "cip-chain-validator",
                    List.of(SkillArtifactType.GRAPH_ASSEMBLY_RESULT.name()),
                    List.of(SkillArtifactType.COMPILER_VALIDATION_BUNDLE.name()),
                    List.of("cip-chain-assembler"),
                    4)),
            List.of(),
            "cyclic");

    String report =
        """
        1. Generate HTTP Trigger element (cip-trigger-generator)
        2. Generate Service Call element for Orders Service.createOrder (cip-service-call-generator)
        3. Generate Script element for Initialization (cip-script-generator)
        4. Generate Script element for Response (cip-script-generator)
        5. Assemble generated-chain.cip.yaml + scripts (cip-chain-assembler)
        6. Validate the assembled chain (cip-chain-validator)
        If you agree, reply **Agree** or **Execute plan** to proceed.
        """
            .trim();

    PlannerContractException ex =
        assertThrows(
            PlannerContractException.class,
            () ->
                projector.project(
                    new DesignPlanReport("1", report),
                    SemanticFixtures.linearOrders(),
                    samplePin(SemanticFixtures.linearOrders(), cyclic)));
    assertTrue(ex.getMessage().contains("cycle"));
  }

  private static String validReport() {
    return """
        1. Analyze requirements and name chain Orders (cip-requirement-analyzer + cip-naming-generator)
        2. Find API Orders API for Orders Service in APIHub for version 2024.4 (APIHub MCP search_rest_api_operations)
        3. Get API operation specification Orders API for Orders Service in APIHub (APIHub MCP get_rest_api_operations_specification)
        4. Resolve External integration target Orders Service from the retrieved spec (binding for cip-service-call-generator)
        5. Generate HTTP Trigger element with interface Orders API (cip-trigger-generator)
        6. Generate Service Call element for Orders Service.createOrder bound to the retrieved spec (cip-service-call-generator)
        7. Generate execution structure and element ordering (cip-structure-generator)
        8. Connect steps trigger → service-call in the execution structure (cip-structure-generator)
        9. Assemble generated-chain.cip.yaml + scripts (cip-chain-assembler)
        10. Validate the assembled chain (cip-chain-validator)
        If you agree, reply **Agree** or **Execute plan** to proceed.
        """
        .trim();
  }

  private static RequirementBrief typedBriefFrom(ChainSemanticRevision revision) {
    return briefFrom(revision).withFacts(List.of(
        new org.qubership.integration.platform.ai.plan.RequirementFact(
            "entry-1", org.qubership.integration.platform.ai.plan.RequirementFactPolarity.POSITIVE,
            org.qubership.integration.platform.ai.plan.RequirementFactKind.CAPABILITY,
            "http-trigger", "Receive orders at a custom HTTP endpoint", "", "receiveOrder", "",
            "POST", "/orders", "", List.of("entry-1"))));
  }

  private static ResolvedCompilerDag typedSampleDag() {
    var dag = sampleDag();
    return new ResolvedCompilerDag(dag.nodes().stream().map(item -> node(
        item.skillId().equals("cip-trigger-generator")
            ? "cip-http-trigger-endpoint-generator" : item.skillId(),
        item.consumes(), item.produces(), item.dependsOn().stream().map(dependency ->
            dependency.equals("cip-trigger-generator")
                ? "cip-http-trigger-endpoint-generator" : dependency).toList(),
        item.topologicalLevel())).toList(), List.of(), "dag");
  }

  private static RequirementBrief briefFrom(ChainSemanticRevision revision) {
    return new RequirementBrief("Orders", List.of(), List.of(), List.of(), List.of(), "summary")
        .withMappingIntents(revision.mappingIntents());
  }

  private static ChainSemanticRevision twoCallsToTheSameOperation() {
    return twoCalls("create-primary", "createTask", "create-secondary", "createTask");
  }

  private static ChainSemanticRevision twoDistinctCalls() {
    return twoCalls("create-task", "createTask", "task-result", "onTaskResult");
  }

  private static ChainSemanticRevision twoCalls(
      String firstServiceCallId,
      String firstOperation,
      String secondServiceCallId,
      String secondOperation) {
    ChainSemanticRevision sample = SemanticFixtures.linearOrders();
    return new ChainSemanticRevision(
        sample.schemaVersion(),
        "revision-repeated-operation",
        "Repeated operation",
        sample.compilerContractVersion(),
        List.of(
            new SemanticEntryPoint(
                "entry-1",
                "trigger-http",
                "call-primary",
                0,
                new SemanticProvenance(List.of()),
                null)),
        List.of(
            new SemanticNode.Trigger(
                "trigger-http", "http-trigger", new SemanticProvenance(List.of())),
            new SemanticNode.ServiceCall(
                "call-primary",
                firstServiceCallId,
                firstOperation,
                new SemanticProvenance(List.of("fact-primary"))),
            new SemanticNode.ServiceCall(
                "call-secondary",
                secondServiceCallId,
                secondOperation,
                new SemanticProvenance(List.of("fact-secondary")))),
        List.of(),
        List.of(
            new SemanticExecutionEdge(
                "edge-1", "trigger-http", "call-primary", null, null, null),
            new SemanticExecutionEdge(
                "edge-2", "call-primary", "call-secondary", null, null, null)),
        List.of(),
        List.of(),
        List.of(),
        List.of(),
        List.of());
  }

  private static RequirementBrief repeatedOperationBrief() {
    return new RequirementBrief("Tasks", List.of(), List.of(), List.of(), List.of(), "summary")
        .withServiceCalls(
            List.of(
                new RequirementServiceCall(
                    "create-primary", "fact-primary", "Salesforce WFM", "createTask"),
                new RequirementServiceCall(
                    "create-secondary", "fact-secondary", "Salesforce WFM", "createTask")));
  }

  private static RequirementBrief distinctCallBrief() {
    return new RequirementBrief("Tasks", List.of(), List.of(), List.of(), List.of(), "summary")
        .withServiceCalls(
            List.of(
                new RequirementServiceCall(
                    "create-task", "fact-primary", "Salesforce WFM", "createTask"),
                new RequirementServiceCall(
                    "task-result", "fact-secondary", "OM", "onTaskResult")));
  }

  private static CompilerRunPin pin(ChainSemanticRevision revision) {
    return samplePin(revision, sampleDag());
  }

  private static Step typedStep(
      String id,
      String summary,
      String owner,
      List<Claim> claims,
      List<String> dependencies) {
    return new Step(
        id, summary, new Owner(OwnerKind.SKILL, owner), claims, dependencies);
  }

  private static DesignPlanContract typedContract(
      ChainSemanticRevision revision,
      CompilerRunPin pin,
      String contractId,
      List<Step> steps) {
    return new DesignPlanContract(
        DesignPlanCaptureAdapter.SCHEMA_VERSION,
        contractId,
        revision.revisionId(),
        pin.subjectSha256(),
        "2024.4",
        steps);
  }

  private static CompilerRunPin samplePin(
      ChainSemanticRevision revision, ResolvedCompilerDag dag) {
    return samplePin(revision, dag, Map.of(), Map.of());
  }

  private static CompilerRunPin samplePin(
      ChainSemanticRevision revision,
      ResolvedCompilerDag dag,
      Map<String, String> skillHashes,
      Map<String, String> addonHashes) {
    return new CompilerRunPin(
        "compiler",
        "1",
        "pkg-digest",
        1,
        "1",
        "catalog-hash",
        dag,
        List.of(),
        skillHashes,
        addonHashes,
        List.of(),
        Kind.CHAIN_SEMANTIC_REVISION.name(),
        revision.schemaVersion(),
        revision.revisionId(),
        "design-input-hash",
        revision.compilerContractVersion(),
        "contract-sha");
  }

  private static ResolvedCompilerDag sampleDag() {
    return new ResolvedCompilerDag(
        List.of(
            node(
                "cip-requirement-analyzer",
                List.of(SkillArtifactType.RAW_USER_REQUEST.name()),
                List.of(SkillArtifactType.REQUIREMENT_BRIEF.name()),
                List.of(),
                0),
            node(
                "cip-naming-generator",
                List.of(SkillArtifactType.REQUIREMENT_BRIEF.name()),
                List.of(SkillArtifactType.NAMING_MANIFEST.name()),
                List.of("cip-requirement-analyzer"),
                1),
            node(
                "cip-trigger-generator",
                List.of(SkillArtifactType.REQUIREMENT_BRIEF.name()),
                List.of(SkillArtifactType.CONFIGURED_TRIGGER_SET.name()),
                List.of(),
                2),
            node(
                "cip-service-call-generator",
                List.of(SkillArtifactType.CONFIGURED_TRIGGER_SET.name()),
                List.of(SkillArtifactType.GRAPH_PATCH.name()),
                List.of("cip-trigger-generator"),
                3),
            node(
                "cip-script-generator",
                List.of(SkillArtifactType.GRAPH_PATCH.name()),
                List.of(SkillArtifactType.GRAPH_PATCH.name()),
                List.of("cip-service-call-generator"),
                4),
            node(
                "cip-transformation-generator",
                List.of(SkillArtifactType.GRAPH_PATCH.name()),
                List.of(SkillArtifactType.GRAPH_PATCH.name()),
                List.of("cip-service-call-generator"),
                4),
            node(
                "cip-structure-generator",
                List.of(SkillArtifactType.CONFIGURED_TRIGGER_SET.name()),
                List.of(SkillArtifactType.CHAIN_STRUCTURE.name()),
                List.of(
                    "cip-trigger-generator",
                    "cip-service-call-generator",
                    "cip-script-generator"),
                5),
            node(
                "cip-chain-assembler",
                List.of(SkillArtifactType.CHAIN_STRUCTURE.name()),
                List.of(SkillArtifactType.GRAPH_ASSEMBLY_RESULT.name()),
                List.of("cip-structure-generator"),
                6),
            node(
                "cip-chain-validator",
                List.of(SkillArtifactType.GRAPH_ASSEMBLY_RESULT.name()),
                List.of(SkillArtifactType.COMPILER_VALIDATION_BUNDLE.name()),
                List.of("cip-chain-assembler"),
                7)),
        List.of(),
        "dag");
  }

  private static ResolvedCompilerNode node(
      String skillId,
      List<String> consumes,
      List<String> produces,
      List<String> dependsOn,
      int level) {
    return new ResolvedCompilerNode(
        skillId,
        "Planning",
        null,
        consumes,
        produces,
        dependsOn,
        null,
        List.of(),
        List.of(),
        true,
        List.of(),
        level,
        0,
        true,
        CompilerNodeExecutionMode.LLM_SKILL,
        null);
  }

  private static ResolvedCompilerNode validationNode(String skillId, int level) {
    return new ResolvedCompilerNode(
        skillId,
        "Validation",
        null,
        List.of(SkillArtifactType.GRAPH_ASSEMBLY_RESULT.name()),
        List.of(
            SkillArtifactType.PRE_BUILD_VALIDATION.name(),
            SkillArtifactType.COMPILER_VALIDATION_BUNDLE.name()),
        List.of("cip-chain-assembler"),
        null,
        List.of(),
        List.of(),
        true,
        List.of(),
        level,
        0,
        true,
        CompilerNodeExecutionMode.JAVA_ADAPTER,
        skillId);
  }
}
