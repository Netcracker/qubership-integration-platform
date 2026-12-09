package org.qubership.integration.platform.ai.plan.mapping;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.qubership.integration.platform.ai.catalog.binding.ResolvedServiceCallBinding;
import org.qubership.integration.platform.ai.compiler.CompilerSkillContextBuilder;
import org.qubership.integration.platform.ai.compiler.CompilerSkillRuntimeEligibility;
import org.qubership.integration.platform.ai.compiler.addon.CompilerSkillAddonContext;
import org.qubership.integration.platform.ai.compiler.addon.CompilerSkillAddonRepository;
import org.qubership.integration.platform.ai.compiler.artifact.CompilationArtifacts;
import org.qubership.integration.platform.ai.compiler.artifact.CompilationArtifacts.AppendCommand;
import org.qubership.integration.platform.ai.compiler.artifact.CompilationArtifacts.Kind;
import org.qubership.integration.platform.ai.compiler.artifact.CompilationArtifacts.Reference;
import org.qubership.integration.platform.ai.compiler.artifact.InMemoryArtifactBlobStore;
import org.qubership.integration.platform.ai.compiler.catalog.CompilerSkillCatalog;
import org.qubership.integration.platform.ai.compiler.policy.CompilerGeneratorSpecIndex;
import org.qubership.integration.platform.ai.plan.BriefMappingValidator;
import org.qubership.integration.platform.ai.plan.RequirementFact;
import org.qubership.integration.platform.ai.plan.RequirementFactKind;
import org.qubership.integration.platform.ai.plan.RequirementFactPolarity;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument.AttributeReference;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument.MappingAction;
import org.qubership.integration.platform.ai.plan.mapping.envelope.MappingEnvelope;
import org.qubership.integration.platform.ai.plan.mapping.schema.MappingSchemaSide;
import org.qubership.integration.platform.ai.plan.model.ChainPlanGraph;
import org.qubership.integration.platform.ai.plan.model.ChainPlanNode;
import org.qubership.integration.platform.ai.plan.model.ChainSection;
import org.qubership.integration.platform.ai.plan.model.PlanProperty;
import org.qubership.integration.platform.ai.productpipeline.artifact.PlanValidationFinding;
import org.qubership.integration.platform.ai.productpipeline.create.design.semantic.ChainSemanticRevision;
import org.qubership.integration.platform.ai.productpipeline.create.design.semantic.SemanticFixtures;
import org.qubership.integration.platform.ai.productpipeline.create.design.semantic.SemanticNode;
import org.qubership.integration.platform.ai.productpipeline.create.design.semantic.SemanticProvenance;
import org.qubership.integration.platform.ai.productpipeline.knowledge.KnowledgeClient;
import org.qubership.integration.platform.ai.productpipeline.knowledge.KnowledgeContextProvider;
import org.qubership.integration.platform.ai.qipknowledge.artifact.MappingCondition;
import org.qubership.integration.platform.ai.qipknowledge.artifact.MappingIntent;
import org.qubership.integration.platform.ai.qipknowledge.artifact.MappingIntentRule;
import org.qubership.integration.platform.ai.qipknowledge.artifact.MappingPort;
import org.qubership.integration.platform.ai.qipknowledge.artifact.MappingRuleStatus;
import org.qubership.integration.platform.ai.qipknowledge.artifact.MappingSource;
import org.qubership.integration.platform.ai.qipknowledge.artifact.MappingValue;
import org.qubership.integration.platform.ai.qipknowledge.artifact.RequirementBrief;
import org.qubership.integration.platform.ai.qipknowledge.pack.CipKnowledgePackRepository;
import org.qubership.integration.platform.ai.qipknowledge.patch.GraphPatchExecutionContext;
import org.qubership.integration.platform.ai.qipknowledge.patch.GraphPatchOwnershipPolicy;

class MappingGenerationPipelineTest {

  private static final String COMPILATION_ID = "conv-map-pipeline";
  private static final String TRANSFORMATION_SKILL = "cip-transformation-generator";
  private static final String SCRIPT_SKILL = "cip-script-generator";
  private static final ObjectMapper MAPPER = new ObjectMapper().registerModule(new JavaTimeModule());

  private CompilationArtifacts artifacts;
  private MappingGenerationPipeline pipeline;
  private JsonNode orderSchema;

  @BeforeEach
  void setUp() throws Exception {
    artifacts =
        new CompilationArtifacts(
            new InMemoryArtifactBlobStore(),
            MAPPER,
            Clock.fixed(Instant.parse("2026-07-30T09:00:00Z"), ZoneOffset.UTC));
    pipeline = new MappingGenerationPipeline(artifacts, MAPPER, contextBuilder());
    orderSchema =
        MAPPER.readTree(
            """
            {
              "type": "object",
              "properties": { "orderId": { "type": "string" } },
              "required": ["orderId"]
            }
            """);
  }

  @Test
  void identityMapper2FakeCapturePassesValidator() {
    persistSide("trigger-http", MappingPort.OUTPUT, orderSchema);
    persistSide("call-1", MappingPort.REQUEST, orderSchema);
    MappingIntent intent = identityOrderId();
    GraphPatchExecutionContext context =
        sampleContext(List.of(pinnedSourceRef()), List.of(intent));

    MappingGenerationPipeline.Result prepared =
        pipeline.prepare(
            COMPILATION_ID,
            TRANSFORMATION_SKILL,
            revisionWith(intent),
            List.of(binding()),
            context);

    assertFalse(prepared.blocked());
    assertFalse(prepared.mappingGenerationContext().isBlank());
    assertTrue(prepared.context().consumedArtifacts().contains(pinnedSourceRef()));
    assertFalse(prepared.envelopeRefs().isEmpty());

    AtomicBoolean skillCalled = new AtomicBoolean();
    MappingEnvelope envelope = loadEnvelope(prepared.envelopeRefs().getFirst());
    MappingDescriptionDocument captured = fakeMapper2Skill(envelope, skillCalled);

    new MappingCaptureValidator().validateMapper2(envelope, intent, captured);
    assertTrue(skillCalled.get());
  }

  @Test
  void missingSchemaEvidenceBlocksUnverifiedMapping() {
    MappingIntent intent =
        new MappingIntent(
            "map-init",
            "trigger-http",
            MappingPort.OUTPUT,
            "node-call",
            MappingPort.REQUEST,
            List.of(
                new MappingIntentRule(
                    "", "commandType", "Set to completeTask.", MappingRuleStatus.USER_DEFINED)));

    MappingGenerationPipeline.Result prepared =
        pipeline.prepare(
            COMPILATION_ID,
            SCRIPT_SKILL,
            revisionWith(intent),
            List.of(binding()),
            sampleContext(List.of(), List.of(intent)));

    assertTrue(prepared.blocked(), "Unverified mapping must not reach a generator");
    assertTrue(artifacts.history(COMPILATION_ID, Kind.MAPPING_SCHEMA_SIDE).isEmpty());
    assertEquals(List.of(), artifacts.history(COMPILATION_ID, Kind.MAPPING_ENVELOPE));
  }

  @Test
  void freezesAnEnvelopeForEachMapperHookBoundToTheServiceCall() throws Exception {
    JsonNode salesforceResponse =
        MAPPER.readTree(
            """
            {
              "type": "object",
              "properties": { "id": { "type": "string" } },
              "required": ["id"]
            }
            """);
    JsonNode omResult =
        MAPPER.readTree(
            """
            {
              "type": "object",
              "properties": { "processId": { "type": "string" } }
            }
            """);
    persistSide("call-a", MappingPort.RESPONSE, salesforceResponse);
    persistSide("call-b", MappingPort.REQUEST, omResult);
    MappingIntent intent = resultMappingIntent();
    GraphPatchExecutionContext context =
        contextWithHookBrief(intent, "fact-after", "node-call-a",
            org.qubership.integration.platform.ai.plan.RequirementElementIntent.Placement.AFTER_HOOK);

    MappingGenerationPipeline.Result prepared =
        pipeline.prepareHookMappings(
            COMPILATION_ID,
            MappingGenerationPipeline.SERVICE_CALL_GENERATOR,
            chainedScriptRevision(List.of(intent)),
            List.of(
                binding("node-call-a", "call-a", "op-a"),
                binding("node-call-b", "call-b", "op-b")),
            context);

    assertFalse(prepared.blocked(), prepared.blockedMessage());
    assertEquals(1, prepared.envelopeRefs().size());
    MappingEnvelope envelope = loadEnvelope(prepared.envelopeRefs().getFirst());
    assertEquals("map-result", envelope.mappingIntentId());
    assertFalse(prepared.mappingGenerationContext().isBlank());
  }

  @Test
  void mappingGeneratorsDoNotClaimAHookBoundIntent() throws Exception {
    JsonNode salesforceResponse =
        MAPPER.readTree(
            """
            {"type": "object", "properties": { "id": { "type": "string" } }}
            """);
    JsonNode omResult =
        MAPPER.readTree(
            """
            {"type": "object", "properties": { "processId": { "type": "string" } }}
            """);
    persistSide("call-a", MappingPort.RESPONSE, salesforceResponse);
    persistSide("call-b", MappingPort.REQUEST, omResult);
    MappingIntent intent = resultMappingIntent();
    GraphPatchExecutionContext context =
        contextWithHookBrief(intent, "fact-after", "node-call-a",
            org.qubership.integration.platform.ai.plan.RequirementElementIntent.Placement.AFTER_HOOK);

    MappingGenerationPipeline.Result prepared =
        pipeline.prepare(
            COMPILATION_ID,
            TRANSFORMATION_SKILL,
            chainedScriptRevision(List.of(intent)),
            List.of(
                binding("node-call-a", "call-a", "op-a"),
                binding("node-call-b", "call-b", "op-b")),
            context);

    assertFalse(prepared.blocked(), prepared.blockedMessage());
    assertEquals(List.of(), prepared.envelopeRefs());
    assertEquals(List.of(), artifacts.history(COMPILATION_ID, Kind.MAPPING_ENVELOPE));
  }

  @Test
  void serviceCallWithoutHooksReceivesNoEnvelope() throws Exception {
    MappingGenerationPipeline.Result prepared =
        pipeline.prepareHookMappings(
            COMPILATION_ID,
            MappingGenerationPipeline.SERVICE_CALL_GENERATOR,
            SemanticFixtures.linear(
                "Orders",
                "revision-orders",
                "trigger-http",
                "node-call",
                "call-1",
                "createOrder",
                "Orders API",
                List.of(),
                List.of()),
            List.of(binding()),
            sampleContext(List.of()));

    assertFalse(prepared.blocked(), prepared.blockedMessage());
    assertEquals(List.of(), prepared.envelopeRefs());
    assertEquals(List.of(), artifacts.history(COMPILATION_ID, Kind.MAPPING_ENVELOPE));
  }

  private static MappingIntent resultMappingIntent() {
    return new MappingIntent(
        "map-result",
        "node-call-a",
        MappingPort.RESPONSE,
        "node-call-b",
        MappingPort.REQUEST,
        List.of(
            new MappingIntentRule(
                "copy-result",
                List.of("fact-result"),
                "$.processId",
                new MappingValue.Copy(
                    new MappingSource.Message("node-call-a", MappingPort.RESPONSE, "$.id")),
                MappingCondition.always(),
                MappingRuleStatus.USER_DEFINED)
                .withMissingSourcePolicy("ERROR")));
  }

  private static GraphPatchExecutionContext contextWithHookBrief(
      MappingIntent intent,
      String sourceFactId,
      String ownerNodeId,
      org.qubership.integration.platform.ai.plan.RequirementElementIntent.Placement placement) {
    var elementIntent =
        new org.qubership.integration.platform.ai.plan.RequirementElementIntent(
            "hook-" + sourceFactId,
            "mapper-2",
            placement,
            ownerNodeId,
            null,
            null,
            null,
            null,
            List.of(),
            List.of(),
            null,
            intent.mappingIntentId());
    RequirementBrief brief =
        new RequirementBrief("goal", List.of(), List.of(), List.of(), List.of(), "summary")
            .withMappingIntents(List.of(intent))
            .withFacts(
                List.of(
                    new RequirementFact(
                        sourceFactId,
                        RequirementFactPolarity.POSITIVE,
                        RequirementFactKind.FIELD_MAPPING,
                        "",
                        "Map the response.",
                        null,
                        null,
                        null,
                        null,
                        null,
                        null,
                        List.of(ownerNodeId),
                        null,
                        elementIntent)));
    return new GraphPatchExecutionContext(
        "run-1",
        MappingGenerationPipeline.SERVICE_CALL_GENERATOR,
        "req-1",
        "graph-1",
        "compiler-1",
        "24.4",
        brief,
        List.of(),
        new ChainPlanGraph("1.0", new ChainSection("id", "name"), List.of(), List.of()),
        GraphPatchOwnershipPolicy.denyAll(),
        "");
  }

  @Test
  void openSchemaCannotResolveMapper2Targets() throws Exception {
    JsonNode emptyObject = MAPPER.readTree("{\"type\": \"object\"}");
    persistSide("trigger-http", MappingPort.OUTPUT, emptyObject);
    persistSide("call-1", MappingPort.REQUEST, emptyObject);
    MappingIntent intent =
        new MappingIntent(
            "map-init",
            "trigger-http",
            MappingPort.OUTPUT,
            "node-call",
            MappingPort.REQUEST,
            List.of(
                new MappingIntentRule(
                    "$.orderId", "$.orderId", null, MappingRuleStatus.PROPOSED)));

    MappingGenerationPipeline.Result prepared =
        pipeline.prepare(
            COMPILATION_ID,
            TRANSFORMATION_SKILL,
            revisionWith(intent),
            List.of(binding()),
            sampleContext(List.of(), List.of(intent)));

    assertTrue(prepared.blocked(), "An open schema does not prove a mapper-2 target");
    assertEquals("MAPPING_UNRESOLVED_SOURCE", prepared.findings().getFirst().code());
    assertEquals(List.of(), artifacts.history(COMPILATION_ID, Kind.MAPPING_ENVELOPE));
  }

  @Test
  void unknownPreservedTargetRetainsTypedFindingsAndBriefIdentity() throws Exception {
    persistSide(
        "trigger-http",
        MappingPort.OUTPUT,
        MAPPER.readTree(
            """
            {
              "type": "object",
              "properties": {
                "executionId": { "type": "string" },
                "subject": { "type": "string" }
              }
            }
            """));
    persistSide(
        "call-1",
        MappingPort.REQUEST,
        MAPPER.readTree(
            """
            {
              "type": "object",
              "properties": { "Subject": { "type": "string" } },
              "required": ["Subject"]
            }
            """));
    MappingIntent intent =
        new MappingIntent(
            "salesforce-create-task",
            "trigger-http",
            MappingPort.OUTPUT,
            "node-call",
            MappingPort.REQUEST,
            List.of(
                new MappingIntentRule("$.subject", "$.Subject", null, MappingRuleStatus.PROPOSED),
                new MappingIntentRule(
                    "$.executionId",
                    "$.preserved.executionId",
                    "preserve for response",
                    MappingRuleStatus.PROPOSED)));

    MappingGenerationPipeline.Result prepared =
        pipeline.prepare(
            COMPILATION_ID,
            SCRIPT_SKILL,
            revisionWith(intent),
            List.of(binding()),
            sampleContext(List.of(pinnedSourceRef()), List.of(intent)));

    assertTrue(prepared.blocked());
    assertFalse(prepared.findings().isEmpty());
    PlanValidationFinding finding =
        prepared.findings().stream()
            .filter(candidate -> "MAPPING_UNKNOWN_TARGET".equals(candidate.code()))
            .findFirst()
            .orElseThrow();
    assertEquals("$.preserved.executionId", finding.mappingDetails().targetPath());
    assertFalse(finding.message().startsWith(BriefMappingValidator.UNRESOLVED_REQUIRED_PREFIX));
    assertEquals("brief-1", finding.mappingDetails().consumedBriefArtifactId());
    assertEquals("hash-brief", finding.mappingDetails().consumedBriefContentHash());
    MappingContractBlockedException blocked =
        new MappingContractBlockedException(prepared.blockedMessage(), prepared.findings());
    assertEquals(prepared.findings(), blocked.findings());
    assertEquals(prepared.blockedMessage(), blocked.getMessage());
  }

  @Test
  void inventedFieldOnUnrelatedApiRetainsUnknownTargetFinding() throws Exception {
    persistSide(
        "trigger-http",
        MappingPort.OUTPUT,
        MAPPER.readTree(
            """
            {
              "type": "object",
              "properties": { "orderId": { "type": "string" } },
              "required": ["orderId"]
            }
            """));
    persistSide(
        "call-1",
        MappingPort.REQUEST,
        MAPPER.readTree(
            """
            {
              "type": "object",
              "properties": { "invoiceId": { "type": "string" } },
              "required": ["invoiceId"]
            }
            """));
    MappingIntent intent =
        new MappingIntent(
            "billing-create-invoice",
            "trigger-http",
            MappingPort.OUTPUT,
            "node-call",
            MappingPort.REQUEST,
            List.of(
                new MappingIntentRule(
                    "$.orderId", "$.notARealInvoiceField", null, MappingRuleStatus.PROPOSED)));

    MappingGenerationPipeline.Result prepared =
        pipeline.prepare(
            COMPILATION_ID,
            TRANSFORMATION_SKILL,
            revisionWith(intent),
            List.of(binding()),
            sampleContext(List.of(pinnedSourceRef()), List.of(intent)));

    assertTrue(prepared.blocked());
    PlanValidationFinding unknown =
        prepared.findings().stream()
            .filter(finding -> "MAPPING_UNKNOWN_TARGET".equals(finding.code()))
            .findFirst()
            .orElseThrow();
    assertEquals("$.notARealInvoiceField", unknown.mappingDetails().targetPath());
    assertTrue(
        prepared.findings().stream()
            .noneMatch(
                finding ->
                    "MAPPING_MISSING_REQUIRED_TARGET".equals(finding.code())
                        && "$.notARealInvoiceField".equals(finding.mappingDetails().targetPath())));
  }

  @Test
  void unresolvedRequiredDoesNotCallMappingGeneratorSkill() {
    persistSide("trigger-http", MappingPort.OUTPUT, orderSchema);
    persistSide("call-1", MappingPort.REQUEST, orderSchema);
    MappingIntent unresolved =
        new MappingIntent(
            "map-init",
            "trigger-http",
            MappingPort.OUTPUT,
            "node-call",
            MappingPort.REQUEST,
            List.of());
    AtomicBoolean skillCalled = new AtomicBoolean();

    MappingGenerationPipeline.Result prepared =
        pipeline.prepare(
            COMPILATION_ID,
            SCRIPT_SKILL,
            revisionWith(unresolved),
            List.of(binding()),
            sampleContext(List.of(), List.of(unresolved)));

    assertTrue(prepared.blocked());
    assertTrue(
        prepared.blockedMessage().startsWith(BriefMappingValidator.UNRESOLVED_REQUIRED_PREFIX));
    if (!prepared.blocked()) {
      fakeMapper2Skill(loadEnvelope(prepared.envelopeRefs().getFirst()), skillCalled);
    }
    assertFalse(skillCalled.get());
  }

  @Test
  void disconnectedLegacyMappingCannotFreezeAnEnvelopeBatch() throws Exception {
    JsonNode looseOrder =
        MAPPER.readTree(
            """
            {
              "type": "object",
              "properties": {
                "orderId": { "type": "string" },
                "quantity": { "type": "integer" }
              },
              "required": ["orderId", "quantity"]
            }
            """);
    persistSide("trigger-http", MappingPort.OUTPUT, looseOrder);
    persistSide("call-a", MappingPort.REQUEST, looseOrder);
    persistSide("call-b", MappingPort.REQUEST, looseOrder);
    MappingIntent downstream =
        new MappingIntent(
            "map-second",
            "site-map-first",
            MappingPort.OUTPUT,
            "node-call-b",
            MappingPort.REQUEST,
            List.of(
                new MappingIntentRule("$.orderId", "$.orderId", null, MappingRuleStatus.USER_DEFINED),
                new MappingIntentRule("$.quantity", "$.quantity", null, MappingRuleStatus.USER_DEFINED)),
            "SCRIPT");
    MappingIntent upstream =
        new MappingIntent(
            "map-first",
            "trigger-http",
            MappingPort.OUTPUT,
            "node-call-a",
            MappingPort.REQUEST,
            List.of(
                new MappingIntentRule(
                    "$.orderId", "$.orderId", null, MappingRuleStatus.USER_DEFINED),
                new MappingIntentRule("$.quantity", "$.quantity", null, MappingRuleStatus.USER_DEFINED)),
            "SCRIPT");
    ChainPlanGraph graph = chainedScriptGraph();
    GraphPatchExecutionContext context =
        new GraphPatchExecutionContext(
            "run-chained",
            SCRIPT_SKILL,
            "req-1",
            "graph-1",
            "compiler-1",
            "24.4",
            new RequirementBrief("goal", List.of(), List.of(), List.of(), List.of(), "summary")
                .withMappingIntents(List.of(downstream, upstream)),
            List.of(),
            graph,
            GraphPatchOwnershipPolicy.denyAll(),
            "");

    MappingGenerationPipeline.Result prepared =
        pipeline.prepare(
            COMPILATION_ID,
            SCRIPT_SKILL,
            chainedScriptRevision(List.of(downstream, upstream)),
            List.of(
                binding("node-call-a", "call-a", "op-a"),
                binding("node-call-b", "call-b", "op-b")),
            context);

    assertTrue(prepared.blocked(), "Disconnected execution cannot establish COPY availability");
    assertEquals(List.of(), prepared.envelopeRefs());
    assertEquals(List.of(), artifacts.history(COMPILATION_ID, Kind.MAPPING_ENVELOPE));
  }

  @Test
  void offHopCopyCannotReachTheScriptGeneratorWithoutAnAvailableOrigin() throws Exception {
    JsonNode salesforceResponse =
        MAPPER.readTree(
            """
            {
              "type": "object",
              "properties": { "id": { "type": "string" } },
              "required": ["id"]
            }
            """);
    JsonNode omResult =
        MAPPER.readTree(
            """
            {
              "type": "object",
              "properties": { "processId": { "type": "string" } }
            }
            """);
    persistSide("call-a", MappingPort.RESPONSE, salesforceResponse);
    persistSide("call-b", MappingPort.REQUEST, omResult);
    MappingIntent intent =
        new MappingIntent(
            "map-result",
            "node-call-a",
            MappingPort.RESPONSE,
            "node-call-b",
            MappingPort.REQUEST,
            List.of(
                new MappingIntentRule(
                    "copy-result",
                    List.of("fact-result"),
                    "$.processId",
                    new MappingValue.Copy(
                        new MappingSource.Message(
                            "trigger-http", MappingPort.OUTPUT, "$.processInstanceId")),
                    MappingCondition.always(),
                    MappingRuleStatus.USER_DEFINED)
                    .withMissingSourcePolicy("ERROR")));

    assertEquals(MappingMechanism.SCRIPT, MappingMechanismSelector.select(intent).orElse(null));

    MappingGenerationPipeline.Result prepared =
        pipeline.prepare(
            COMPILATION_ID,
            SCRIPT_SKILL,
            chainedScriptRevision(List.of(intent)),
            List.of(
                binding("node-call-a", "call-a", "op-a"),
                binding("node-call-b", "call-b", "op-b")),
            sampleContext(List.of(), List.of(intent)));

    assertTrue(prepared.blocked(), "An off-hop path without a confirmed origin cannot become a script");
    assertEquals(List.of(), artifacts.history(COMPILATION_ID, Kind.MAPPING_ENVELOPE));
  }

  @Test
  void unresolvedRequiredBlocksScriptGeneratorForEmptyRules() {
    persistSide("trigger-http", MappingPort.OUTPUT, orderSchema);
    persistSide("call-1", MappingPort.REQUEST, orderSchema);
    MappingIntent unresolved =
        new MappingIntent(
            "map-init",
            "trigger-http",
            MappingPort.OUTPUT,
            "node-call",
            MappingPort.REQUEST,
            List.of());

    MappingGenerationPipeline.Result prepared =
        pipeline.prepare(
            COMPILATION_ID,
            SCRIPT_SKILL,
            revisionWith(unresolved),
            List.of(binding()),
            sampleContext(List.of(), List.of(unresolved)));

    assertTrue(prepared.blocked());
    assertTrue(
        prepared.blockedMessage().startsWith(BriefMappingValidator.UNRESOLVED_REQUIRED_PREFIX));
  }

  @Test
  void shouldScheduleImplementationOfApprovedBusinessBehaviorWithoutAuthorSelectedScriptTopology() {
    var prepared = pipeline.prepare(COMPILATION_ID, SCRIPT_SKILL,
        SemanticFixtures.linearOrdersWithCompleteTask(), List.of(),
        completeTaskContext(completeTaskGraph(), completeTaskBrief()));
    assertFalse(prepared.blocked(), prepared.blockedMessage());
    assertEquals(List.of(), prepared.envelopeRefs());
    assertEquals(List.of(SemanticFixtures.COMPLETE_TASK_NODE_ID), prepared.context().editTargetNodeIds());
    assertTrue(prepared.context().behaviorTasks().containsKey(SemanticFixtures.COMPLETE_TASK_NODE_ID),
        prepared.context().behaviorTasks().toString());
  }

  @Test
  void schedulesTheApprovedBehaviorShellWithoutMappingIntents() {
    var graph = completeTaskGraph();
    var revision = SemanticFixtures.linearOrdersWithCompleteTask();
    String nodeId = SemanticFixtures.COMPLETE_TASK_NODE_ID;
    var brief = completeTaskBrief().withFacts(List.of(
        ScriptAuthorityTestFixtures.generatedBehavior(nodeId, "Return Hello world")));

    var prepared = pipeline.prepare(COMPILATION_ID, SCRIPT_SKILL, revision, List.of(),
        completeTaskContext(graph, brief));

    assertFalse(prepared.blocked(), prepared.blockedMessage());
    assertEquals(List.of(nodeId), prepared.context().editTargetNodeIds());
    assertTrue(prepared.mappingGenerationContext().contains("Behavior-owned script generation for " + nodeId + ": Return Hello world"),
        prepared.mappingGenerationContext());
  }

  @org.junit.jupiter.params.ParameterizedTest
  @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
  void behaviorContextNamesOnlyCompilerPreservedOrigins(boolean supplied) {
    var intent = identityOrderId();
    var graph = new ChainPlanGraph("1.0", new ChainSection("id", "Orders"), List.of(
        new ChainPlanNode("typed-copy", "script", "Copy", null, 1,
            List.of(new PlanProperty("mappingIntentId", intent.mappingIntentId())))), List.of());
    var brief = new RequirementBrief("Typed copy", List.of(), List.of(), List.of(), List.of(), "summary")
        .withMappingIntents(List.of(intent));
    if (supplied) {
      String body = "exchange.in.body = [orderId: 'supplied']";
      brief = brief.withFacts(List.of(ScriptAuthorityTestFixtures.suppliedFact("typed-copy", body)));
      graph = graph.withNodeProperty("typed-copy", "script", body);
    }
    var text = contextBuilder().renderBehaviorScriptGenerationContext(brief, List.of(), graph, revisionWith(intent));
    var origin = new org.qubership.integration.platform.ai.qipknowledge.artifact.MappingSource.Message(
        intent.sourceRef(), intent.sourcePort(), "$");
    assertEquals(!supplied, text.contains("exchange.getProperty('" + CopyMappingPlanner.contextId(origin) + "')"), text);
    assertEquals(!supplied, text.contains("populated by node 'typed-copy'. Only readable downstream of that node."), text);
  }

  @Test
  void typedCopyShellRemainsRequiredUntilItsBodyIsFilled() {
    MappingIntent intent =
        new MappingIntent(
            "map-init",
            "trigger-http",
            MappingPort.OUTPUT,
            "node-call",
            MappingPort.REQUEST,
            List.of(
                new MappingIntentRule(
                    "$.name", "$.fullName", "uppercase the name", MappingRuleStatus.USER_DEFINED)));
    var graph = new ChainPlanGraph("1.0", new ChainSection("id", "Orders"), List.of(
        new ChainPlanNode("typed-copy", "script", "Copy", null, 1,
            List.of(new PlanProperty("mappingIntentId", intent.mappingIntentId())))), List.of());
    var brief = new RequirementBrief("Typed copy", List.of(), List.of(), List.of(), List.of(), "summary")
        .withMappingIntents(List.of(intent));
    var context = completeTaskContext(graph, brief);
    assertEquals(List.of("typed-copy"), pipeline.requiredBlankScriptNodeIds(
        SCRIPT_SKILL, revisionWith(intent), graph, context));
    assertEquals(List.of(), pipeline.requiredBlankScriptNodeIds(SCRIPT_SKILL, revisionWith(intent),
        graph.withNodeProperty("typed-copy", "script", "return 1"), context));
  }

  @Test
  void admittedCopyDoesNotAuthorizeAnExtraScriptDuringGeneration() {
    var mapping = identityOrderId();
    var graph = new ChainPlanGraph("1.0", new ChainSection("id", "Orders"), List.of(
        new ChainPlanNode("typed-copy", "script", "Copy", null, 1,
            List.of(new PlanProperty("mappingIntentId", mapping.mappingIntentId()))),
        new ChainPlanNode("extra-script", "script", "Extra", null, 2,
            List.of(new PlanProperty("script", "exchange.in.body = [invented:true]")))), List.of());
    var brief = new RequirementBrief("Typed copy", List.of(), List.of(), List.of(), List.of(), "summary")
        .withMappingIntents(List.of(mapping));
    var prepared = pipeline.prepare(COMPILATION_ID, SCRIPT_SKILL, revisionWith(mapping), List.of(binding()),
        completeTaskContext(graph, brief));
    assertTrue(prepared.blocked(), prepared.blockedMessage());
    assertTrue(prepared.blockedMessage().contains("extra-script"), prepared.blockedMessage());
    assertEquals(List.of(), prepared.envelopeRefs());
  }

  @Test
  void suppliedOnlyScriptNeedsNoGeneratedBody() {
    var brief = completeTaskBrief().withFacts(List.of(ScriptAuthorityTestFixtures.suppliedFact(
        SemanticFixtures.COMPLETE_TASK_NODE_ID, "  return 1\n")));
    var prepared = pipeline.prepare(COMPILATION_ID, SCRIPT_SKILL,
        SemanticFixtures.linearOrdersWithCompleteTask(), List.of(),
        completeTaskContext(org.qubership.integration.platform.ai.qipknowledge.validation.RequestedElementValues
            .seedBodies(completeTaskGraph(), brief.facts()), brief));
    assertFalse(prepared.blocked(), prepared.blockedMessage());
    assertEquals(List.of(), prepared.envelopeRefs());
    assertEquals(List.of(), prepared.context().editTargetNodeIds());
  }

  @Test
  void emptyIntentsWithoutBehaviorScriptsKeepEmptyContext() {
    MappingGenerationPipeline.Result prepared =
        pipeline.prepare(
            COMPILATION_ID,
            SCRIPT_SKILL,
            SemanticFixtures.linearOrders(),
            List.of(),
            sampleContext(List.of()));

    assertFalse(prepared.blocked(), prepared.blockedMessage());
    assertTrue(prepared.mappingGenerationContext().isBlank());
    assertTrue(prepared.envelopeRefs().isEmpty());
  }

  @Test
  void unverifiedBriefMappingStillBlocksWhenRevisionMappingListIsEmpty() {
    MappingIntent intent =
        new MappingIntent(
            "map-init",
            "trigger-http",
            MappingPort.OUTPUT,
            "node-call",
            MappingPort.REQUEST,
            List.of(
                new MappingIntentRule(
                    "", "commandType", "Set to completeTask.", MappingRuleStatus.USER_DEFINED)));
    ChainSemanticRevision revision = SemanticFixtures.withoutMappingBodies(revisionWith(intent));

    MappingGenerationPipeline.Result prepared =
        pipeline.prepare(
            COMPILATION_ID,
            SCRIPT_SKILL,
            revision,
            List.of(binding()),
            sampleContext(List.of(), List.of(intent)));

    assertTrue(revision.mappingIntents().isEmpty());
    assertTrue(prepared.blocked(), "The brief remains authoritative even when revision bodies are empty");
    assertEquals(List.of(), artifacts.history(COMPILATION_ID, Kind.MAPPING_ENVELOPE));
  }

  @Test
  void productionDoesNotShipMappingCodegenPhases() throws Exception {
    Path root = Path.of("src/main/java");
    if (!Files.isDirectory(root)) {
      root = Path.of("ai-service/src/main/java");
    }
    assertTrue(Files.isDirectory(root), "production sources not found at " + root.toAbsolutePath());
    List<String> forbidden =
        List.of(
            "ScriptConfigurationPhase.java",
            "SimpleScriptExecutor.java",
            "MappingFlowExecutor.java",
            "Mapper2ConfigurationPhase.java",
            "SimpleMapper2Executor.java");
    try (Stream<Path> walk = Files.walk(root)) {
      List<Path> leftovers =
          walk.filter(path -> forbidden.contains(path.getFileName().toString())).toList();
      assertTrue(leftovers.isEmpty(), "deleted mapping codegen still present: " + leftovers);
    }
  }

  private MappingEnvelope loadEnvelope(Reference reference) {
    return artifacts.payload(
        artifacts.get(COMPILATION_ID, reference).orElseThrow(), MappingEnvelope.class);
  }

  private static MappingDescriptionDocument fakeMapper2Skill(
      MappingEnvelope envelope, AtomicBoolean skillCalled) {
    skillCalled.set(true);
    return new MappingDescriptionDocument(
        envelope.source(), envelope.target(), List.of(), List.of(identityAction(envelope)));
  }

  private static MappingAction identityAction(MappingEnvelope envelope) {
    AttributeReference source = attributeRef(envelope.idToPath(), "$.orderId");
    AttributeReference target = attributeRef(envelope.idToPath(), "$.orderId");
    return new MappingAction("action-order-id", List.of(source), target, null);
  }

  private static AttributeReference attributeRef(Map<String, String> idToPath, String jsonPath) {
    List<String> pathIds = new ArrayList<>();
    for (Map.Entry<String, String> entry : idToPath.entrySet()) {
      if (jsonPath.equals(entry.getValue())) {
        pathIds.add(entry.getKey());
      }
    }
    if (pathIds.isEmpty()) {
      pathIds.add("missing-" + jsonPath.replace("$.", ""));
    }
    return new AttributeReference("body", pathIds);
  }

  private void persistSide(String serviceCallId, MappingPort direction, JsonNode schema) {
    artifacts.append(
        new AppendCommand(
            COMPILATION_ID,
            Kind.MAPPING_SCHEMA_SIDE,
            "1",
            "test",
            "1",
            new MappingSchemaSide(
                "1",
                serviceCallId,
                "op-1",
                direction,
                "application/json",
                null,
                "sha-test",
                "test-provenance",
                schema),
            List.of(),
            null));
  }

  private static MappingIntent identityOrderId() {
    return new MappingIntent(
        "map-init",
        "trigger-http",
        MappingPort.OUTPUT,
        "node-call",
        MappingPort.REQUEST,
        List.of(
            new MappingIntentRule("copy-order", List.of("fact-order"), "$.orderId",
                new org.qubership.integration.platform.ai.qipknowledge.artifact.MappingValue.Copy(
                    new org.qubership.integration.platform.ai.qipknowledge.artifact.MappingSource.Message(
                        "trigger-http", MappingPort.OUTPUT, "$.orderId")),
                org.qubership.integration.platform.ai.qipknowledge.artifact.MappingCondition.always(),
                MappingRuleStatus.USER_DEFINED).withMissingSourcePolicy("ERROR")
                .withSchemaPins(Map.of("source", "sha-test", "target", "sha-test"))));
  }

  private static ChainSemanticRevision revisionWith(MappingIntent intent) {
    return SemanticFixtures.linear(
        "Orders",
        "revision-orders",
        "trigger-http",
        "node-call",
        "call-1",
        "createOrder",
        "Orders API",
        List.of(intent),
        List.of());
  }

  private static ResolvedServiceCallBinding binding() {
    return binding("node-call", "call-1", "op-1");
  }

  private static ResolvedServiceCallBinding binding(
      String targetNodeId, String serviceCallId, String operationId) {
    return new ResolvedServiceCallBinding(
        targetNodeId,
        serviceCallId,
        "INTEGRATION",
        "sys-1",
        "sg-1",
        "spec-1",
        operationId,
        "http",
        "POST",
        "/orders",
        "createOrder",
        ResolvedServiceCallBinding.Source.EXISTING_CATALOG,
        "2024.4",
        "evidence-" + serviceCallId,
        "");
  }

  private static ChainPlanGraph chainedScriptGraph() {
    return new ChainPlanGraph(
        "1.0",
        new ChainSection("id", "name"),
        List.of(
            new ChainPlanNode("trigger-http", "http-trigger", "Trigger", null, 1, List.of()),
            new ChainPlanNode(
                "site-map-first",
                "script",
                "Map first",
                null,
                2,
                List.of(new PlanProperty("mappingIntentId", "map-first"))),
            new ChainPlanNode(
                "site-map-second",
                "script",
                "Map second",
                null,
                3,
                List.of(new PlanProperty("mappingIntentId", "map-second"))),
            new ChainPlanNode("node-call-a", "service-call", "Call A", null, 4, List.of()),
            new ChainPlanNode("node-call-b", "service-call", "Call B", null, 5, List.of())),
        List.of());
  }

  private static ChainSemanticRevision chainedScriptRevision(List<MappingIntent> intents) {
    ChainSemanticRevision base = SemanticFixtures.linearOrders();
    return new ChainSemanticRevision(
        base.schemaVersion(),
        base.revisionId(),
        base.chainIdentity(),
        base.compilerContractVersion(),
        base.entryPoints(),
        List.of(
            new SemanticNode.Trigger(
                "trigger-http", "http-trigger", new SemanticProvenance(List.of())),
            new SemanticNode.Operation(
                "site-map-first", "script", new SemanticProvenance(List.of())),
            new SemanticNode.ServiceCall(
                "node-call-a", "call-a", "createOrder", new SemanticProvenance(List.of())),
            new SemanticNode.ServiceCall(
                "node-call-b", "call-b", "createTask", new SemanticProvenance(List.of()))),
        base.regions(),
        base.executionEdges(),
        base.containment(),
        intents,
        base.constraints(),
        base.assumptions(),
        base.citations());
  }

  private static Reference pinnedSourceRef() {
    return new Reference(Kind.REQUIREMENT_BRIEF, "brief-1", "hash-brief");
  }

  private static GraphPatchExecutionContext completeTaskContext(
      ChainPlanGraph graph, RequirementBrief brief) {
    return new GraphPatchExecutionContext(
        "run-1",
        SCRIPT_SKILL,
        "req-1",
        "graph-1",
        "compiler-1",
        "24.4",
        brief,
        List.of(),
        graph,
        GraphPatchOwnershipPolicy.denyAll(),
        "");
  }

  private static ChainPlanGraph completeTaskGraph() {
    return new ChainPlanGraph(
        "1.0",
        new ChainSection("id", "Orders"),
        List.of(
            new ChainPlanNode("trigger-http", "http-trigger", "Trigger", null, 1, List.of()),
            new ChainPlanNode(
                SemanticFixtures.COMPLETE_TASK_NODE_ID,
                "script",
                "completeTask",
                null,
                2,
                List.of()),
            new ChainPlanNode("node-call", "service-call", "Call", null, 3, List.of())),
        List.of());
  }

  private static RequirementBrief completeTaskBrief() {
    return new RequirementBrief("goal", List.of(), List.of(), List.of(), List.of(), "summary")
        .withFacts(
            List.of(
                new RequirementFact(
                    SemanticFixtures.COMPLETE_TASK_FACT_ID,
                    RequirementFactPolarity.POSITIVE,
                    RequirementFactKind.BEHAVIOR,
                    "",
                    "Respond with commandType=completeTask")));
  }

  private static GraphPatchExecutionContext sampleContext(List<Reference> consumed) {
    return sampleContext(consumed, List.of());
  }

  private static GraphPatchExecutionContext sampleContext(
      List<Reference> consumed, List<MappingIntent> mappingIntents) {
    ChainPlanGraph graph =
        new ChainPlanGraph("1.0", new ChainSection("id", "name"), List.of(), List.of());
    return new GraphPatchExecutionContext(
        "run-1",
        TRANSFORMATION_SKILL,
        "req-1",
        "graph-1",
        "compiler-1",
        "24.4",
        new RequirementBrief("goal", List.of(), List.of(), List.of(), List.of(), "summary")
            .withMappingIntents(mappingIntents),
        consumed,
        graph,
        GraphPatchOwnershipPolicy.denyAll(),
        "");
  }

  private static CompilerSkillContextBuilder contextBuilder() {
    CipKnowledgePackRepository repository = Mockito.mock(CipKnowledgePackRepository.class);
    CompilerSkillAddonRepository addonRepository = Mockito.mock(CompilerSkillAddonRepository.class);
    when(addonRepository.loadForSkill(Mockito.anyString()))
        .thenReturn(CompilerSkillAddonContext.empty());
    when(repository.loadCompilerGeneratorSpecIndex())
        .thenReturn(new CompilerGeneratorSpecIndex(List.of()));
    when(repository.loadCompilerSkillCatalog()).thenReturn(new CompilerSkillCatalog(List.of()));
    return new CompilerSkillContextBuilder(
        MAPPER,
        repository,
        addonRepository,
        Mockito.mock(CompilerSkillRuntimeEligibility.class),
        Mockito.mock(KnowledgeClient.class),
        Mockito.mock(KnowledgeContextProvider.class));
  }
}
