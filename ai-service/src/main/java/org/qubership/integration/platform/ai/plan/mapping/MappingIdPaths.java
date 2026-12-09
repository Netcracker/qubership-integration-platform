package org.qubership.integration.platform.ai.plan.mapping;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument.ArrayType;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument.Attribute;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument.CompoundType;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument.DataType;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument.MessageSchema;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument.ObjectType;

/** Walks mapper-2 message schemas, exposing each attribute with its ancestor chain. */
public final class MappingIdPaths {

  private MappingIdPaths() {}

  /** Attribute id to name path for one side of a mapping. */
  public static Map<String, String> idToPath(MessageSchema schema) {
    Map<String, String> paths = new LinkedHashMap<>();
    if (schema != null) {
      walk(schema, (chain, path) -> paths.put(chain.getLast().id(), path));
    }
    return paths;
  }

  /** Visits each attribute with its ancestors, outermost first, and its name path. */
  public static void walk(MessageSchema schema, BiConsumer<List<Attribute>, String> visitor) {
    walk(schema.headers(), List.of(), "headers", visitor);
    walk(schema.properties(), List.of(), "properties", visitor);
    walk(childAttributes(schema.body()), List.of(), "$", visitor);
  }

  private static void walk(
      List<Attribute> attributes,
      List<Attribute> ancestors,
      String prefix,
      BiConsumer<List<Attribute>, String> visitor) {
    for (Attribute attribute : attributes) {
      List<Attribute> chain = new ArrayList<>(ancestors);
      chain.add(attribute);
      String path = prefix + "." + attribute.name();
      visitor.accept(List.copyOf(chain), path);
      walk(childAttributes(attribute.type()), chain, path, visitor);
    }
  }

  private static List<Attribute> childAttributes(DataType type) {
    if (type instanceof ObjectType object) {
      return object.schema().attributes();
    }
    if (type instanceof ArrayType array) {
      return childAttributes(array.itemType());
    }
    if (type instanceof CompoundType compound) {
      List<Attribute> children = new ArrayList<>();
      for (DataType variant : compound.types()) {
        children.addAll(childAttributes(variant));
      }
      return children;
    }
    return List.of();
  }
}
