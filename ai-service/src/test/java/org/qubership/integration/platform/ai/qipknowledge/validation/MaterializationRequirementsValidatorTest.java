package org.qubership.integration.platform.ai.qipknowledge.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.qubership.integration.platform.ai.compiler.addon.CompilerSkillAddonBuildSupport;
import org.qubership.integration.platform.ai.compiler.addon.CompilerSkillAddonRepository;
import org.qubership.integration.platform.ai.compiler.addon.MaterializationRequirementsLoader;
import org.qubership.integration.platform.ai.plan.model.ChainPlanGraph;
import org.qubership.integration.platform.ai.plan.model.ChainPlanNode;
import org.qubership.integration.platform.ai.plan.model.ChainSection;
import org.qubership.integration.platform.ai.plan.model.PlanProperty;
import org.qubership.integration.platform.ai.plan.RequirementElementIntent;
import org.qubership.integration.platform.ai.plan.RequirementFact;
import org.qubership.integration.platform.ai.plan.RequirementFactKind;
import org.qubership.integration.platform.ai.plan.RequirementFactPolarity;
import org.qubership.integration.platform.ai.qipknowledge.artifact.MappingIntent;
import org.qubership.integration.platform.ai.qipknowledge.artifact.MappingIntentRule;
import org.qubership.integration.platform.ai.qipknowledge.artifact.MappingPort;
import org.qubership.integration.platform.ai.qipknowledge.artifact.RequirementBrief;
import org.qubership.integration.platform.ai.qipknowledge.CipKnowledgePackFixturePaths;
import org.qubership.integration.platform.ai.qipknowledge.pack.CipKnowledgePackBuildGenerator;

class MaterializationRequirementsValidatorTest {

  private static final String ADDON_PACK_ROOT_PROPERTY = "qip.ai.qipknowledge.addon-pack-root";

  private MaterializationRequirementsValidator validator;
  private String previousAddonPackRoot;

  @BeforeEach
  void setUp(@TempDir Path outputDir, @TempDir Path addonRoot) throws Exception {
    previousAddonPackRoot = System.getProperty(ADDON_PACK_ROOT_PROPERTY);
    Path fixtureAddonRoot = CipKnowledgePackFixturePaths.addonRoot();
    Files.createDirectories(addonRoot.resolve("global"));
    Files.createDirectories(addonRoot.resolve("skills"));
    try (var globals = Files.newDirectoryStream(fixtureAddonRoot.resolve("global"))) {
      for (Path global : globals) {
        Files.copy(global, addonRoot.resolve("global").resolve(global.getFileName()));
      }
    }
    try (var addons = Files.newDirectoryStream(fixtureAddonRoot.resolve("skills"), "*.addon.md")) {
      for (Path addon : addons) {
        Files.copy(addon, addonRoot.resolve("skills").resolve(addon.getFileName()));
      }
    }
    Files.writeString(
        addonRoot.resolve("global/materialization-requirements.yaml"),
        """
        version: 1
        elementRequirements:
          if:
            ownerGenerator: cip-routing-generator
            requiredProperties:
              - condition
              - foo
            examples:
              condition: "${exchangeProperty.lang} == 'fr'"
              foo: "overlay-only"
        """);

    System.setProperty(ADDON_PACK_ROOT_PROPERTY, addonRoot.toString());
    CipKnowledgePackBuildGenerator.generate(CipKnowledgePackFixturePaths.packRoot(), outputDir);
    CompilerSkillAddonBuildSupport.materialize(
        addonRoot, outputDir.resolve(CipKnowledgePackFixturePaths.PACK_DIR));

    CompilerSkillAddonRepository addonRepository =
        CompilerSkillAddonRepository.forFilesystem(
            outputDir, CipKnowledgePackFixturePaths.packVersion(), getClass().getClassLoader());
    validator =
        new MaterializationRequirementsValidator(new MaterializationRequirementsLoader(addonRepository));
  }

  @AfterEach
  void restoreAddonPackRoot() {
    if (previousAddonPackRoot == null) {
      System.clearProperty(ADDON_PACK_ROOT_PROPERTY);
    } else {
      System.setProperty(ADDON_PACK_ROOT_PROPERTY, previousAddonPackRoot);
    }
  }

  @Test
  void rejectsInlineScriptHooksWithoutTheirExecutableBody() {
    ChainPlanGraph graph = new ChainPlanGraph("1.0", new ChainSection("demo", null),
        List.of(new ChainPlanNode("call", "service-call", "Call", null, null,
            List.of(new PlanProperty("integrationOperationId", "operation-id"),
                new PlanProperty("before", "{\"type\":\"script\",\"propertiesFilename\":\"before.groovy\"}")))), List.of());
    var issues = validator.validate(graph);
    assertEquals(1, issues.size());
    assertEquals("cip-service-call-generator", issues.get(0).ownerCapabilityId());
    assertTrue(issues.get(0).message().contains("before.script"));
    ChainPlanGraph complete = new ChainPlanGraph("1.0", graph.chain(),
        List.of(new ChainPlanNode("call", "service-call", "Call", null, null,
            List.of(new PlanProperty("integrationOperationId", "operation-id"),
                new PlanProperty("before", "{\"type\":\"script\",\"script\":\"exchange.message.body = '{}'\"}")))), List.of());
    assertTrue(validator.validate(complete).isEmpty());
  }

  @Test
  void returnsNoIssuesWhenRequiredPropertyPresent() {
    ChainPlanGraph graph =
        new ChainPlanGraph(
            "1.0",
            new ChainSection("demo", "Demo"),
            List.of(
                new ChainPlanNode(
                    "if-1",
                    "if",
                    "If",
                    null,
                    null,
                    List.of(new PlanProperty("condition", "${lang} == 'fr'")))),
            List.of());

    assertTrue(validator.validate(graph).isEmpty());
  }

  @Test
  void flagsMissingRequiredProperty() {
    ChainPlanGraph graph =
        new ChainPlanGraph(
            "1.0",
            new ChainSection("demo", "Demo"),
            List.of(new ChainPlanNode("if-1", "if", "If", null, null, List.of())),
            List.of());

    var issues = validator.validate(graph);
    assertEquals(1, issues.size());
    assertFalse(issues.get(0).message().isBlank());
    assertEquals("cip-routing-generator", issues.get(0).ownerCapabilityId());
    assertTrue(issues.get(0).message().contains("condition"));
    var json = new ObjectMapper().valueToTree(issues.get(0));
    assertEquals("MISSING_REQUIRED_PROPERTY", json.path("findingCode").asText());
    assertEquals("if-1", json.path("originRecordId").asText());
    assertEquals("/properties/condition", json.path("fieldPointer").asText());
  }

  @Test
  void ignoresAddonOverlayRequiredPropertiesThatAreNotOnTheContract() {
    ChainPlanGraph graph =
        new ChainPlanGraph(
            "1.0",
            new ChainSection("demo", "Demo"),
            List.of(
                new ChainPlanNode(
                    "if-1",
                    "if",
                    "If",
                    null,
                    null,
                    List.of(new PlanProperty("condition", "${lang} == 'fr'")))),
            List.of());

    var issues = validator.validate(graph);
    assertTrue(
        issues.stream().noneMatch(issue -> issue.message().contains("'foo'")),
        issues.toString());
  }

  @Test
  void acceptsMapperHookWhoseMappingBodyIsAnObject() {
    ChainPlanGraph graph = serviceCallGraph(
        "{\"type\":\"mapper-2\",\"mappingDescription\":{\"actions\":[]}}");

    assertTrue(validator.validate(graph).isEmpty(), validator.validate(graph).toString());
  }

  @Test
  void flagsMapperHookWhoseMappingBodyIsMissing() {
    ChainPlanGraph graph = serviceCallGraph("{\"type\":\"mapper-2\"}");

    var issues = validator.validate(graph);
    assertEquals(1, issues.size());
    assertEquals("cip-service-call-generator", issues.get(0).ownerCapabilityId());
    assertTrue(issues.get(0).message().contains("before.mappingDescription"));
  }

  @Test
  void acceptsMapperHookBoundToAMapper2Intent() {
    var issues =
        MaterializationRequirementsValidator.validateRequestedHooks(
            serviceCallGraph("{\"type\":\"mapper-2\",\"mappingDescription\":{\"actions\":[]}}"),
            brief(hookFact("map-init"), copyIntent()));

    assertTrue(issues.isEmpty(), issues.toString());
  }

  @Test
  void flagsMapperHookWithoutAnApprovedMappingIntent() {
    var issues =
        MaterializationRequirementsValidator.validateRequestedHooks(
            serviceCallGraph("{\"type\":\"mapper-2\",\"mappingDescription\":{\"actions\":[]}}"),
            brief(hookFact(null), copyIntent()));

    assertEquals(1, issues.size());
    assertEquals("MAPPING_HOOK_UNBOUND", issues.get(0).findingCode());
    assertTrue(issues.get(0).message().contains("has no mappingIntentId"), issues.get(0).message());
  }

  @Test
  void flagsMapperHookBoundToAnIntentThatRequiresScript() {
    var issues =
        MaterializationRequirementsValidator.validateRequestedHooks(
            serviceCallGraph("{\"type\":\"mapper-2\",\"mappingDescription\":{\"actions\":[]}}"),
            brief(hookFact("map-init"), expressionIntent()));

    assertEquals(1, issues.size());
    assertEquals("MAPPING_HOOK_UNBOUND", issues.get(0).findingCode());
    assertTrue(
        issues.get(0).message().contains("does not resolve to mapper-2"),
        issues.get(0).message());
  }

  @Test
  void flagsMapperHookBoundToAnUnknownMappingIntent() {
    var issues =
        MaterializationRequirementsValidator.validateRequestedHooks(
            serviceCallGraph("{\"type\":\"mapper-2\",\"mappingDescription\":{\"actions\":[]}}"),
            brief(hookFact("map-other"), copyIntent()));

    assertEquals(1, issues.size());
    assertTrue(issues.get(0).message().contains("unknown mapping intent"), issues.get(0).message());
  }

  @Test
  void flagsMapperHookWithoutExecutableBodyWhenTheBindingIsApproved() {
    var issues =
        MaterializationRequirementsValidator.validateRequestedHooks(
            serviceCallGraph("{\"type\":\"mapper-2\"}"), brief(hookFact("map-init"), copyIntent()));

    assertEquals(1, issues.size());
    assertEquals("MISSING_REQUIRED_PROPERTY", issues.get(0).findingCode());
    assertEquals("/properties/before.mappingDescription", issues.get(0).fieldPointer());
  }

  @Test
  void nullGraphFailsClosedWhenContractIsPresent() {
    assertThrows(IllegalStateException.class, () -> validator.validate(null));
  }

  private static ChainPlanGraph serviceCallGraph(String beforeHook) {
    return new ChainPlanGraph(
        "1.0",
        new ChainSection("demo", null),
        List.of(
            new ChainPlanNode(
                "node-call",
                "service-call",
                "Call",
                null,
                null,
                List.of(
                    new PlanProperty("integrationOperationId", "operation-id"),
                    new PlanProperty("before", beforeHook)))),
        List.of());
  }

  private static RequirementBrief brief(
      RequirementFact fact, MappingIntent mappingIntent) {
    return new RequirementBrief("Orders", List.of(), List.of(), List.of(), List.of(), "summary")
        .withFacts(List.of(fact))
        .withMappingIntents(List.of(mappingIntent));
  }

  private static RequirementFact hookFact(String mappingIntentId) {
    return new RequirementFact(
        "hook-fact",
        RequirementFactPolarity.POSITIVE,
        RequirementFactKind.BEHAVIOR,
        null,
        "Map the outbound request.",
        null,
        null,
        null,
        null,
        null,
        null,
        List.of("node-call"),
        null,
        new RequirementElementIntent(
            "before-hook",
            "mapper-2",
            RequirementElementIntent.Placement.BEFORE_HOOK,
            "node-call",
            null,
            null,
            null,
            null,
            List.of(),
            List.of(),
            null,
            mappingIntentId));
  }

  private static MappingIntent copyIntent() {
    return new MappingIntent(
        "map-init",
        "node-call",
        MappingPort.RESPONSE,
        "node-call",
        MappingPort.REQUEST,
        List.of(new MappingIntentRule("$.orderId", "$.orderId", null)));
  }

  private static MappingIntent expressionIntent() {
    return new MappingIntent(
        "map-init",
        "node-call",
        MappingPort.RESPONSE,
        "node-call",
        MappingPort.REQUEST,
        List.of(new MappingIntentRule("$.orderId", "$.orderId", "uppercase the order id")));
  }
}
