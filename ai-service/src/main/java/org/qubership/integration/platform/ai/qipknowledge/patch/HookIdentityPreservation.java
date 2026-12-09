package org.qubership.integration.platform.ai.qipknowledge.patch;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * Fills the identity keys (type, throwException, item id/code) that a partial hook patch omits from the
 * current hook value, so a mapper-2 edit that sends only mappingDescription does not drop the hook type.
 */
final class HookIdentityPreservation {

  private static final String SERVICE_CALL = "service-call";
  private static final String BEFORE = "before";
  private static final String AFTER = "after";
  private static final Set<String> HOOK_CONTAINER_KEYS =
      Set.of("handlerContainer", "chainFailureHandlerContainer");
  private static final String TYPE = "type";
  private static final String ID = "id";
  private static final String SCRIPT = "script";
  private static final String MAPPING_DESCRIPTION = "mappingDescription";
  private static final String MAPPER_2 = "mapper-2";
  private static final String NONE = "none";

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private HookIdentityPreservation() {}

  static String preserve(String nodeType, String key, String incoming, String current) {
    if (HOOK_CONTAINER_KEYS.contains(key) || (SERVICE_CALL.equals(nodeType) && BEFORE.equals(key))) {
      return preserveHook(incoming, current);
    }
    if (SERVICE_CALL.equals(nodeType) && AFTER.equals(key)) {
      return preserveAfterItems(incoming, current);
    }
    return incoming;
  }

  private static String preserveHook(String incoming, String current) {
    JsonNode patched = parse(incoming);
    if (!(patched instanceof ObjectNode hook)) {
      return incoming;
    }
    JsonNode baseline = parse(current);
    ObjectNode merged = fillFromBaseline(hook, baseline instanceof ObjectNode base ? base : null);
    return merged.equals(hook) ? incoming : write(merged);
  }

  private static String preserveAfterItems(String incoming, String current) {
    JsonNode patched = parse(incoming);
    if (patched == null) {
      return incoming;
    }
    Map<String, ObjectNode> baselineById = itemsById(parse(current));
    JsonNode merged;
    if (patched instanceof ArrayNode items) {
      ArrayNode mergedItems = MAPPER.createArrayNode();
      items.forEach(item -> mergedItems.add(preserveItem(item, baselineById)));
      merged = mergedItems;
    } else {
      merged = preserveItem(patched, baselineById);
    }
    return merged.equals(patched) ? incoming : write(merged);
  }

  private static JsonNode preserveItem(JsonNode item, Map<String, ObjectNode> baselineById) {
    if (!(item instanceof ObjectNode hook)) {
      return item;
    }
    return fillFromBaseline(hook, baselineById.get(text(hook, ID)));
  }

  private static Map<String, ObjectNode> itemsById(JsonNode node) {
    Map<String, ObjectNode> byId = new HashMap<>();
    if (node == null) {
      return byId;
    }
    JsonNode items = node.isArray() ? node : MAPPER.createArrayNode().add(node);
    for (JsonNode item : items) {
      if (item instanceof ObjectNode object && text(object, ID) != null) {
        byId.put(text(object, ID), object);
      }
    }
    return byId;
  }

  private static ObjectNode fillFromBaseline(ObjectNode patched, ObjectNode baseline) {
    ObjectNode merged = patched.deepCopy();
    String patchedType = text(patched, TYPE);
    String baselineType = baseline == null ? null : text(baseline, TYPE);
    if (NONE.equals(baselineType)) {
      baselineType = null;
    }
    if (patchedType != null && baselineType != null && !patchedType.equals(baselineType)) {
      return merged;
    }
    String type = patchedType != null ? patchedType : inferredType(patched, baselineType);
    if (patchedType == null && type != null) {
      merged.put(TYPE, type);
    }
    if (baseline != null) {
      baseline.fields().forEachRemaining(field -> {
        String key = field.getKey();
        if (!merged.has(key)
            && !TYPE.equals(key)
            && !MAPPING_DESCRIPTION.equals(key)
            && !(SCRIPT.equals(key) && MAPPER_2.equals(type))) {
          merged.set(key, field.getValue().deepCopy());
        }
      });
    }
    return merged;
  }

  /**
   * A patch that carries a mapping body without a type converts the hook to mapper-2; otherwise the
   * stored type wins so a partial patch does not change the mechanism.
   */
  private static String inferredType(ObjectNode patched, String baselineType) {
    boolean mapperBody = patched.has(MAPPING_DESCRIPTION);
    if (baselineType != null && (!SCRIPT.equals(baselineType) || !mapperBody)) {
      return baselineType;
    }
    return mapperBody ? MAPPER_2 : null;
  }

  private static String text(JsonNode node, String field) {
    JsonNode value = node.get(field);
    return value != null && value.isTextual() && !value.asText().isBlank() ? value.asText() : null;
  }

  private static JsonNode parse(String value) {
    if (value == null || value.isBlank()) {
      return null;
    }
    try {
      return MAPPER.readTree(value);
    } catch (JsonProcessingException e) {
      return null;
    }
  }

  private static String write(JsonNode node) {
    try {
      return MAPPER.writeValueAsString(node);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException(e);
    }
  }
}
