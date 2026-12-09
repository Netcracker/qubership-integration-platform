package org.qubership.integration.platform.ai.qipknowledge.validation;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.qubership.integration.platform.ai.compiler.ScriptBodyPromptRedaction;
import org.qubership.integration.platform.ai.compiler.addon.MaterializationRequirements;
import org.qubership.integration.platform.ai.compiler.addon.MaterializationRequirements.ElementRequirement;
import org.qubership.integration.platform.ai.compiler.addon.MaterializationRequirementsLoader;
import org.qubership.integration.platform.ai.compiler.contract.ClasspathCompilerContractRepository;
import org.qubership.integration.platform.ai.compiler.contract.CompilerContract;
import org.qubership.integration.platform.ai.compiler.contract.CompilerContract.ElementContract;
import org.qubership.integration.platform.ai.compiler.contract.CompilerContractRepository;
import org.qubership.integration.platform.ai.plan.model.ChainPlanGraph;
import org.qubership.integration.platform.ai.plan.model.ChainPlanNode;
import org.qubership.integration.platform.ai.plan.model.PlanProperty;
import org.qubership.integration.platform.ai.plan.RequirementElementIntent.Placement;
import org.qubership.integration.platform.ai.plan.RequirementFact;
import org.qubership.integration.platform.ai.plan.RequirementFactPolarity;
import org.qubership.integration.platform.ai.plan.mapping.HookMappingBindings;
import org.qubership.integration.platform.ai.plan.mapping.MappingExecutionSite;
import org.qubership.integration.platform.ai.plan.mapping.MappingMechanism;
import org.qubership.integration.platform.ai.plan.mapping.MappingMechanismSelector;
import org.qubership.integration.platform.ai.qipknowledge.artifact.MappingIntent;
import org.qubership.integration.platform.ai.qipknowledge.artifact.RequirementBrief;

/**
 * Validates required materialization properties from {@link CompilerContract.ElementContract}.
 * Addon overlay supplies owner and examples only.
 */
@ApplicationScoped
public class MaterializationRequirementsValidator {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private final MaterializationRequirementsLoader loader;
  private final CompilerContractRepository contractRepository;

  @Inject
  public MaterializationRequirementsValidator(
      MaterializationRequirementsLoader loader, CompilerContractRepository contractRepository) {
    this.loader = Objects.requireNonNull(loader, "loader");
    this.contractRepository = Objects.requireNonNull(contractRepository, "contractRepository");
  }

  public MaterializationRequirementsValidator(MaterializationRequirementsLoader loader) {
    this(loader, new ClasspathCompilerContractRepository());
  }

  public List<ValidationIssue> validate(ChainPlanGraph graph) {
    CompilerContract contract = contractRepository.require(CompilerContract.V1);
    if (graph == null || graph.nodes() == null || graph.nodes().isEmpty()) {
      throw new IllegalStateException("Chain plan graph is required for materialization validation");
    }

    MaterializationRequirements overlay = loader.load();
    List<ValidationIssue> issues = new ArrayList<>();
    int issueCounter = 1;
    for (ChainPlanNode node : graph.nodes()) {
      String elementType = normalizeType(node.type());
      if (elementType.isEmpty()) {
        continue;
      }
      ElementContract element = contract.elements().get(elementType);
      if (element == null) {
        continue;
      }
      ElementRequirement overlayRequirement = overlay.elementRequirements().get(elementType);
      if ("service-call".equals(elementType) && node.properties() != null) {
        for (PlanProperty property : node.properties()) {
          if ("before".equals(property.key()) || "after".equals(property.key())) {
            String missing = missingHookBodyKey(property.value());
            if (missing != null) {
              issues.add(materializationBlocker(issueCounter++, node, elementType,
                  property.key() + "." + missing, overlayRequirement));
            }
          }
        }
      }
      if (isMapper2ContainerMissing(node, "handleValidationAction", "handlerContainer")) {
        issues.add(materializationBlocker(issueCounter++, node, elementType,
            "handlerContainer.mappingDescription", overlayRequirement));
      }
      if (isMapper2ContainerMissing(node, "handleChainFailureAction", "chainFailureHandlerContainer")) {
        issues.add(materializationBlocker(issueCounter++, node, elementType,
            "chainFailureHandlerContainer.mappingDescription", overlayRequirement));
      }
      if (element.requiredProperties().isEmpty()) {
        continue;
      }
      for (String propertyKey : element.requiredProperties()) {
        if (hasNonBlankProperty(node, propertyKey)) {
          continue;
        }
        issues.add(
            materializationBlocker(
                issueCounter++,
                node,
                elementType,
                propertyKey,
                overlayRequirement));
      }
    }
    return List.copyOf(issues);
  }

  /** Returns the missing body key of a hook: {@code script}, {@code mappingDescription}, or null. */
  private static String missingHookBodyKey(String value) {
    try {
      JsonNode hooks = MAPPER.readTree(value);
      if (hooks == null) {
        return null;
      }
      for (JsonNode hook : hooks.isArray() ? hooks : List.of(hooks)) {
        String type = hook.path("type").asText("");
        if ("script".equals(type)
            && !ScriptBodyPromptRedaction.isPresentScriptBody(hook.path("script").asText(null))) {
          return "script";
        }
        if ("mapper-2".equals(type) && !HookMappingBindings.hasMappingDescription(hook)) {
          return "mappingDescription";
        }
      }
      return null;
    } catch (JsonProcessingException | IllegalArgumentException error) {
      return "script";
    }
  }

  /** A mapper-2 handler container carries its own mapping body; only its shape is checked. */
  private static boolean isMapper2ContainerMissing(
      ChainPlanNode node, String actionKey, String containerKey) {
    if (node.properties() == null
        || !"mapper-2".equals(MappingExecutionSite.propertyValue(node, actionKey))) {
      return false;
    }
    String container = MappingExecutionSite.propertyValue(node, containerKey);
    if (container == null || container.isBlank()) {
      return true;
    }
    try {
      JsonNode body = MAPPER.readTree(container);
      return body == null
          || !"mapper-2".equals(body.path("type").asText("mapper-2"))
          || !HookMappingBindings.hasMappingDescription(body);
    } catch (JsonProcessingException | IllegalArgumentException error) {
      return true;
    }
  }

  public static List<ValidationIssue> validateRequestedHooks(
      ChainPlanGraph graph, RequirementBrief brief) {
    List<ValidationIssue> issues = new ArrayList<>();
    if (graph == null || graph.nodes() == null || brief == null || brief.facts() == null) {
      return List.of();
    }
    for (var fact : brief.facts()) {
      var intent = fact.elementIntent();
      if (intent == null || fact.polarity() != RequirementFactPolarity.POSITIVE
          || intent.placement() != Placement.BEFORE_HOOK && intent.placement() != Placement.AFTER_HOOK) {
        continue;
      }
      String key = intent.placement() == Placement.BEFORE_HOOK ? "before" : "after";
      boolean mapper = HookMappingBindings.isMapperHook(intent);
      if (mapper) {
        ValidationIssue bindingIssue = unboundMapperHookIssue(brief, fact, key);
        if (bindingIssue != null) {
          issues.add(bindingIssue);
          continue;
        }
      }
      var owner = graph.nodes().stream().filter(node -> node.nodeId().equals(intent.ownerInteractionId()))
          .findFirst().orElse(null);
      boolean implemented = owner != null && owner.properties().stream()
          .filter(property -> key.equals(property.key()))
          .anyMatch(property -> mapper
              ? hasExecutableMapperHook(property.value())
              : hasExecutableScriptHook(property.value(), intent));
      if (!implemented) {
        String bodyKey = mapper ? "mappingDescription" : "script";
        issues.add(new ValidationIssue("requested-hook-" + fact.sourceFactId(), ValidationSeverity.BLOCKER,
            "Node '" + intent.ownerInteractionId() + "' is missing the approved inline " + key
                + " " + (mapper ? "mapper mappingDescription" : "script") + " (sourceFactId="
                + fact.sourceFactId() + ").",
            "cip-service-call-generator", List.of(intent.ownerInteractionId()), List.of(),
            mapper
                ? "Implement this fact in the owner's native " + key
                    + " hook with a complete mapper mappingDescription and its approved values."
                    + " A standalone Mapper does not satisfy this hook."
                : "Implement this fact in the owner's native " + key
                    + " hook with a complete Groovy script and its approved values."
                    + " A standalone Script does not satisfy this hook.",
            "MISSING_REQUIRED_PROPERTY", intent.ownerInteractionId(),
            "/properties/" + key + "." + bodyKey));
      }
    }
    return List.copyOf(issues);
  }

  private static boolean hasExecutableMapperHook(String value) {
    try {
      JsonNode hooks = MAPPER.readTree(value);
      if (hooks == null) {
        return false;
      }
      for (JsonNode hook : hooks.isArray() ? hooks : List.of(hooks)) {
        if ("mapper-2".equals(hook.path("type").asText())
            && HookMappingBindings.hasMappingDescription(hook)) {
          return true;
        }
      }
    } catch (JsonProcessingException | IllegalArgumentException error) {
      return false;
    }
    return false;
  }

  /**
   * A mapper hook implements an approved mapping intent, so a hook whose binding is missing or
   * resolves to SCRIPT would scaffold nothing; the owner generator is told instead.
   */
  private static ValidationIssue unboundMapperHookIssue(
      RequirementBrief brief, RequirementFact fact, String key) {
    var intent = fact.elementIntent();
    String mappingIntentId = intent.mappingIntentId();
    String problem;
    if (mappingIntentId == null || mappingIntentId.isBlank()) {
      problem = "has no mappingIntentId";
    } else {
      MappingIntent bound = HookMappingBindings.boundIntent(brief, mappingIntentId);
      if (bound == null) {
        problem = "names unknown mapping intent '" + mappingIntentId + "'";
      } else if (MappingMechanismSelector.select(bound).orElse(null) != MappingMechanism.MAPPER_2) {
        problem = "binds mapping intent '"
            + mappingIntentId
            + "', which does not resolve to mapper-2";
      } else {
        return null;
      }
    }
    return new ValidationIssue(
        "requested-hook-binding-" + fact.sourceFactId(),
        ValidationSeverity.BLOCKER,
        "Mapper hook on node '"
            + intent.ownerInteractionId()
            + "' ("
            + key
            + " hook) "
            + problem
            + " (sourceFactId="
            + fact.sourceFactId()
            + ").",
        "cip-service-call-generator",
        List.of(intent.ownerInteractionId()),
        List.of(),
        "Bind the hook to the approved mapping intent through elementIntent mappingIntentId, or"
            + " implement the hook as a Groovy script hook when the intent requires SCRIPT.",
        "MAPPING_HOOK_UNBOUND",
        fact.sourceFactId(),
        "/elementIntent/mappingIntentId");
  }

  private static boolean hasExecutableScriptHook(String value) {
    return hasExecutableScriptHook(value, null);
  }

  private static boolean hasExecutableScriptHook(String value,
      org.qubership.integration.platform.ai.plan.RequirementElementIntent intent) {
    try {
      JsonNode hooks = MAPPER.readTree(value);
      if (hooks != null) {
        for (JsonNode hook : hooks.isArray() ? hooks : List.of(hooks)) {
          if ("script".equals(hook.path("type").asText())
              && ScriptBodyPromptRedaction.isPresentScriptBody(hook.path("script").asText(null))
              && (intent == null || intent.exactValues().stream().allMatch(hook.path("script").asText()::contains)
                  && intent.requestedProperties().stream().allMatch(property ->
                      Objects.equals(property.value(), hook.path(property.key()).asText(null))))) {
            return true;
          }
        }
      }
    } catch (JsonProcessingException | IllegalArgumentException error) {
      return false;
    }
    return false;
  }

  private static boolean hasNonBlankProperty(ChainPlanNode node, String propertyKey) {
    if (node.properties() == null) {
      return false;
    }
    for (PlanProperty property : node.properties()) {
      if (!propertyKey.equals(property.key())) {
        continue;
      }
      if ("script".equals(propertyKey)) {
        return ScriptBodyPromptRedaction.isPresentScriptBody(property.value());
      }
      if (property.value() != null && !property.value().isBlank()) {
        return true;
      }
    }
    return false;
  }

  private static ValidationIssue materializationBlocker(
      int issueCounter,
      ChainPlanNode node,
      String elementType,
      String propertyKey,
      ElementRequirement overlayRequirement) {
    String owner = ownerFor(propertyKey, overlayRequirement);
    String example =
        overlayRequirement != null ? overlayRequirement.examples().get(propertyKey) : null;
    String message =
        "Node '"
            + node.nodeId()
            + "' ("
            + elementType
            + ") is missing required materialization property '"
            + propertyKey
            + "'";
    String suggestedFix = suggestedFix(propertyKey, owner, example);
    return new ValidationIssue(
        "materialization-" + issueCounter,
        ValidationSeverity.BLOCKER,
        message,
        owner,
        List.of(node.nodeId()),
        List.of(),
        suggestedFix,
        "MISSING_REQUIRED_PROPERTY",
        node.nodeId(),
        "/properties/" + propertyKey.replace("~", "~0").replace("/", "~1"));
  }

  private static String ownerFor(String propertyKey, ElementRequirement overlayRequirement) {
    if (propertyKey.startsWith("before.") || propertyKey.startsWith("after.")) {
      return "cip-service-call-generator";
    }
    if (propertyKey.startsWith("handlerContainer.")) {
      return "cip-validation-generator";
    }
    if (propertyKey.startsWith("chainFailureHandlerContainer.")) {
      return "cip-chain-failure-handler-generator";
    }
    if (overlayRequirement != null
        && overlayRequirement.ownerGenerator() != null
        && !overlayRequirement.ownerGenerator().isBlank()) {
      return overlayRequirement.ownerGenerator();
    }
    return CompilerPlanValidator.OWNER_CAPABILITY_ID;
  }

  private static String suggestedFix(String propertyKey, String owner, String example) {
    if (propertyKey.endsWith(".script")
        && (propertyKey.startsWith("before.") || propertyKey.startsWith("after."))) {
      return "Include the complete Groovy script body inside the native before/after hook through "
          + owner;
    }
    if (propertyKey.endsWith(".mappingDescription")
        && (propertyKey.startsWith("before.") || propertyKey.startsWith("after."))) {
      return "Include a complete mapper mappingDescription inside the native before/after hook"
          + " through "
          + owner;
    }
    if (propertyKey.endsWith(".mappingDescription")) {
      return "Include a complete mapper mappingDescription in "
          + propertyKey
          + " through "
          + owner;
    }
    return example != null && !example.isBlank()
        ? "Add " + propertyKey + " through " + owner + ", for example '" + example + "'"
        : "Add " + propertyKey + " through " + owner;
  }

  private static String normalizeType(String type) {
    return type != null ? type.trim() : "";
  }
}
