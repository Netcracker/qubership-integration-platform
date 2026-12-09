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
  void rejectsMapper2HooksWithoutTheirMappingDescription() {
    ChainPlanGraph graph = new ChainPlanGraph("1.0", new ChainSection("demo", null),
        List.of(new ChainPlanNode("call", "service-call", "Call", null, null,
            List.of(new PlanProperty("integrationOperationId", "operation-id"),
                new PlanProperty("before", "{\"type\":\"mapper-2\"}"),
                new PlanProperty("after", "[{\"id\":\"mapper-fact\",\"type\":\"mapper-2\"}]")))), List.of());
    var issues = validator.validate(graph);
    assertEquals(2, issues.size());
    assertEquals("cip-service-call-generator", issues.get(0).ownerCapabilityId());
    assertTrue(issues.get(0).message().contains("before.mappingDescription"));
    assertTrue(issues.get(1).message().contains("after.mappingDescription"));
    ChainPlanGraph complete = new ChainPlanGraph("1.0", graph.chain(),
        List.of(new ChainPlanNode("call", "service-call", "Call", null, null,
            List.of(new PlanProperty("integrationOperationId", "operation-id"),
                new PlanProperty("before", "{\"type\":\"mapper-2\",\"mappingDescription\":\"{}\"}"),
                new PlanProperty("after", "[{\"id\":\"mapper-fact\",\"type\":\"mapper-2\",\"mappingDescription\":\"{}\"}]")))), List.of());
    assertTrue(validator.validate(complete).isEmpty());
  }

  @Test
  void rejectsMapper2HandlerContainersWithoutTheirMappingDescription() {
    ChainPlanGraph graph = new ChainPlanGraph("1.0", new ChainSection("demo", null),
        List.of(new ChainPlanNode("trigger", "http-trigger", "Trigger", null, null,
            List.of(new PlanProperty("handleValidationAction", "mapper-2"),
                new PlanProperty("handlerContainer", "{\"type\":\"mapper-2\"}"),
                new PlanProperty("handleChainFailureAction", "mapper-2"),
                new PlanProperty("chainFailureHandlerContainer", "{\"type\":\"mapper-2\"}")))), List.of());
    var issues = validator.validate(graph);
    assertEquals(2, issues.size());
    assertEquals("cip-validation-generator", issues.get(0).ownerCapabilityId());
    assertTrue(issues.get(0).message().contains("handlerContainer.mappingDescription"));
    assertEquals("cip-chain-failure-handler-generator", issues.get(1).ownerCapabilityId());
    assertTrue(issues.get(1).message().contains("chainFailureHandlerContainer.mappingDescription"));
  }

  @Test
  void requestedMapperHookNeedsItsMappingDescription() {
    var intent =
        new org.qubership.integration.platform.ai.plan.RequirementElementIntent(
            "hook-reply",
            "mapper-2",
            org.qubership.integration.platform.ai.plan.RequirementElementIntent.Placement.BEFORE_HOOK,
            "call",
            null,
            null,
            null,
            null,
            List.of(),
            List.of(),
            null,
            "map-init");
    var fact =
        new org.qubership.integration.platform.ai.plan.RequirementFact(
            "fact-reply",
            org.qubership.integration.platform.ai.plan.RequirementFactPolarity.POSITIVE,
            org.qubership.integration.platform.ai.plan.RequirementFactKind.FIELD_MAPPING,
            "",
            "Map the request body.",
            null,
            null,
            null,
            null,
            null,
            null,
            List.of("call"),
            null,
            intent);
    ChainPlanGraph graph = new ChainPlanGraph("1.0", new ChainSection("demo", null),
        List.of(new ChainPlanNode("call", "service-call", "Call", null, null,
            List.of(new PlanProperty("integrationOperationId", "operation-id")))), List.of());

    var issues = MaterializationRequirementsValidator.validateRequestedHooks(graph, List.of(fact));

    assertEquals(1, issues.size());
    assertTrue(issues.get(0).message().contains("mapper mappingDescription"));
    assertEquals("/properties/before.mappingDescription", issues.get(0).fieldPointer());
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
  void nullGraphFailsClosedWhenContractIsPresent() {
    assertThrows(IllegalStateException.class, () -> validator.validate(null));
  }
}
