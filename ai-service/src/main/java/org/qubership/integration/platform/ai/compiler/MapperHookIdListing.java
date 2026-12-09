package org.qubership.integration.platform.ai.compiler;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import org.qubership.integration.platform.ai.plan.mapping.MappingExecutionSite;
import org.qubership.integration.platform.ai.plan.mapping.MappingIdPaths;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument.MessageSchema;
import org.qubership.integration.platform.ai.plan.model.ChainPlanGraph;
import org.qubership.integration.platform.ai.plan.model.ChainPlanNode;
import org.qubership.integration.platform.ai.plan.model.PlanProperty;

/**
 * Lists the attribute ids of each stored mapper-2 mapping, so an edit copies them instead of
 * writing attribute names into paths.
 */
final class MapperHookIdListing {

  private static final List<String> HOOK_KEYS = List.of("before", "after");

  private MapperHookIdListing() {}

  static String render(ChainPlanGraph graph, ObjectMapper objectMapper) {
    if (graph == null || graph.nodes() == null) {
      return "";
    }
    StringBuilder listing = new StringBuilder();
    for (ChainPlanNode node : graph.nodes()) {
      if (MappingExecutionSite.isMapper2(node)) {
        appendMapping(
            listing, node.nodeId(), MappingExecutionSite.mappingDescription(node), null, objectMapper);
      }
      for (String key : HOOK_KEYS) {
        for (JsonNode hook : hooks(propertyValue(node, key), objectMapper)) {
          JsonNode mappingDescription = hook.path("mappingDescription");
          if (!mappingDescription.isMissingNode() && !mappingDescription.isNull()) {
            appendMapping(
                listing,
                node.nodeId() + " " + key,
                mappingJson(mappingDescription),
                hook.path("target"),
                objectMapper);
          }
        }
      }
    }
    return listing.toString();
  }

  private static void appendMapping(
      StringBuilder listing,
      String owner,
      String mappingJson,
      JsonNode target,
      ObjectMapper objectMapper) {
    if (mappingJson == null) {
      return;
    }
    try {
      MappingDescriptionDocument document =
          objectMapper.readValue(mappingJson, MappingDescriptionDocument.class);
      MessageSchema targetSchema =
          target != null && target.isObject()
              ? objectMapper.convertValue(target, MessageSchema.class)
              : document.target();
      if (document.source() == null || targetSchema == null) {
        return;
      }
      listing.append("mapper-2 attribute ids for ").append(owner)
          .append(" (path = ids outermost first):\n");
      appendSchema(listing, "source", document.source());
      appendSchema(listing, "target", targetSchema);
      listing.append('\n');
    } catch (JsonProcessingException | IllegalArgumentException unreadable) {
      // Unreadable mappings are reported by the write-side validator, not by this listing.
    }
  }

  private static void appendSchema(StringBuilder listing, String side, MessageSchema schema) {
    MappingIdPaths.walk(
        schema,
        (chain, path) ->
            listing.append("  ").append(side).append(' ').append(path).append(": ")
                .append(chain.stream()
                    .map(attribute -> '"' + attribute.id() + '"')
                    .collect(Collectors.joining(", ", "[", "]")))
                .append('\n'));
  }

  private static List<JsonNode> hooks(String value, ObjectMapper objectMapper) {
    if (value == null || value.isBlank()) {
      return List.of();
    }
    try {
      JsonNode node = objectMapper.readTree(value);
      if (!node.isArray()) {
        return List.of(node);
      }
      List<JsonNode> items = new ArrayList<>();
      node.forEach(items::add);
      return items;
    } catch (JsonProcessingException unreadable) {
      return List.of();
    }
  }

  private static String mappingJson(JsonNode mappingDescription) {
    return mappingDescription.isTextual()
        ? mappingDescription.asText()
        : mappingDescription.toString();
  }

  private static String propertyValue(ChainPlanNode node, String key) {
    if (node.properties() == null) {
      return null;
    }
    for (PlanProperty property : node.properties()) {
      if (property != null && key.equals(property.key())) {
        return property.value();
      }
    }
    return null;
  }
}
