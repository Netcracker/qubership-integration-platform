package org.qubership.integration.platform.ai.plan.mapping;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument.ArrayType;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument.Attribute;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument.AttributeReference;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument.CompoundType;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument.Constant;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument.ConstantReference;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument.DataType;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument.ElementReference;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument.MappingAction;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument.MessageSchema;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument.ObjectType;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument.Transformation;
import org.qubership.integration.platform.ai.plan.mapping.envelope.MappingEnvelope;

/**
 * Checks mapper-2 captures against the AtlasMap interpreter mapping contract. Does not call
 * AtlasMap or apply a sample body.
 */
public final class Mapper2ContractValidator {

  private static final String PREFIX = "Mapping contract:";

  // Same grammar as the mapper build DictionaryEntryParser, which the interpreter applies to every
  // dictionary entry after the first.
  private static final Pattern DICTIONARY_ENTRY =
      Pattern.compile("((?:[^=;\\\\]|\\\\[=;\\\\])*)=((?:[^=;\\\\]|\\\\[=;\\\\])*)");

  private Mapper2ContractValidator() {}

  public static void validate(MappingEnvelope envelope, MappingDescriptionDocument captured) {
    Objects.requireNonNull(envelope, "envelope");
    Objects.requireNonNull(captured, "captured");
    validateSchemas(envelope.source(), envelope.target(), captured);
  }

  // Edit flow has no brief, so the schemas stored with the mapping are the only contract available.
  public static void validateStored(MappingDescriptionDocument captured, MessageSchema hookTarget) {
    Objects.requireNonNull(captured, "captured");
    MessageSchema target = hookTarget != null ? hookTarget : captured.target();
    if (captured.source() == null || target == null) {
      throw contract("source and target schemas are required");
    }
    validateSchemas(captured.source(), target, captured);
  }

  private static void validateSchemas(
      MessageSchema source, MessageSchema target, MappingDescriptionDocument captured) {
    if (source == null || target == null) {
      throw contract("source and target schemas are required");
    }
    requireUniqueIds("source", source);
    requireUniqueIds("target", target);
    requireUniqueConstantIds(captured);
    Set<String> writtenTargets = new HashSet<>();
    for (MappingAction action : captured.actions()) {
      validateAction(source, target, captured, action);
      requireSingleWriter(writtenTargets, action);
    }
  }

  /**
   * One target attribute is written by one action. {@code AtlasMapInterpreter.fillActions} turns
   * every action into its own AtlasMap mapping, so two actions on one target ship two mappings for
   * one output field and the document never says which of them applies.
   */
  private static void requireSingleWriter(Set<String> writtenTargets, MappingAction action) {
    AttributeReference target = action.target();
    List<String> steps =
        target.path().stream().map(step -> step == null ? "" : step.trim()).toList();
    String key =
        "target " + target.kind().trim().toLowerCase(Locale.ROOT) + " " + String.join("/", steps);
    if (!writtenTargets.add(key)) {
      throw contract(key + " is written by two actions; map each target attribute once");
    }
  }

  // A repeated id inside one schema resolves to the first match, so later rules would be checked
  // against the wrong attribute.
  private static void requireUniqueIds(String side, MessageSchema schema) {
    Set<String> seen = new HashSet<>();
    MappingIdPaths.walk(
        schema,
        (chain, path) -> {
          String id = chain.getLast().id();
          if (id != null && !seen.add(id)) {
            throw contract(
                side + " schema declares attribute id '" + id + "' twice; every attribute needs"
                    + " its own id");
          }
        });
  }

  private static void requireUniqueConstantIds(MappingDescriptionDocument captured) {
    Set<String> seen = new HashSet<>();
    for (Constant constant : captured.constants()) {
      if (constant.id() != null && !seen.add(constant.id())) {
        throw contract("constant id '" + constant.id() + "' is declared twice");
      }
    }
  }

  private static void validateAction(
      MessageSchema source,
      MessageSchema target,
      MappingDescriptionDocument captured,
      MappingAction action) {
    if (action.sources().isEmpty() || action.target() == null) {
      throw contract("cannot define input or output fields");
    }
    List<Boolean> sourceArrays = new ArrayList<>();
    for (ElementReference reference : action.sources()) {
      sourceArrays.add(resolveSourceIsArray(source, captured, reference));
    }
    boolean targetIsArray = isArray(requireAttribute(target, action.target()).type());
    validateSupportedMappings(sourceArrays, targetIsArray, action.transformation() == null);
    validateTransformation(action.transformation());
  }

  private static boolean resolveSourceIsArray(
      MessageSchema source, MappingDescriptionDocument captured, ElementReference reference) {
    return switch (reference) {
      case ConstantReference constantReference -> {
        if (!hasConstant(captured, constantReference.constantId())) {
          throw contract("cannot find constant '" + constantReference.constantId() + "'");
        }
        yield false;
      }
      case AttributeReference attributeReference ->
          isArray(requireAttribute(source, attributeReference).type());
    };
  }

  /**
   * Walks an attribute reference side by side, outermost first, so every step must own the next.
   * {@code kind} names the list the outermost id belongs to, which keeps a body id from resolving as
   * a header id.
   */
  private static Attribute requireAttribute(MessageSchema schema, AttributeReference reference) {
    List<String> path = reference.path();
    if (path.isEmpty()) {
      throw contract("mapping action has no attribute path");
    }
    List<Attribute> level = rootAttributes(schema, reference.kind());
    Attribute attribute = null;
    for (int step = 0; step < path.size(); step++) {
      String id = path.get(step);
      attribute = level == null ? null : findChild(level, id);
      if (attribute == null) {
        throw contract(
            step == 0
                ? "attribute '" + id + "' is not a " + reference.kind() + " attribute"
                : "attribute '" + id + "' is not a child of the path above it");
      }
      level = childAttributes(attribute.type());
    }
    return attribute;
  }

  private static List<Attribute> rootAttributes(MessageSchema schema, String kind) {
    if ("header".equals(kind)) {
      return schema.headers();
    }
    if ("property".equals(kind)) {
      return schema.properties();
    }
    if ("body".equals(kind)) {
      List<Attribute> body = childAttributes(schema.body());
      if (body == null) {
        throw contract("message body has no attributes to map");
      }
      return body;
    }
    throw contract(
        "attribute reference kind '" + kind + "' is unknown; expected header, property or body");
  }

  private static Attribute findChild(List<Attribute> attributes, String id) {
    for (Attribute attribute : attributes) {
      if (id.equals(attribute.id())) {
        return attribute;
      }
    }
    return null;
  }

  private static List<Attribute> childAttributes(DataType type) {
    if (type instanceof ObjectType objectType) {
      return objectType.schema().attributes();
    }
    if (type instanceof ArrayType arrayType) {
      return childAttributes(arrayType.itemType());
    }
    // Any alternative may supply the child: a stored mapper must stay editable, so the union is accepted.
    if (type instanceof CompoundType compoundType) {
      List<Attribute> children = new ArrayList<>();
      boolean container = false;
      for (DataType variant : compoundType.types()) {
        List<Attribute> variantChildren = childAttributes(variant);
        if (variantChildren != null) {
          container = true;
          children.addAll(variantChildren);
        }
      }
      return container ? children : null;
    }
    return null;
  }

  private static void validateSupportedMappings(
      List<Boolean> sourceArrays, boolean targetIsArray, boolean noTransformation) {
    boolean anyArray = sourceArrays.contains(true);
    boolean anyPrimitive = sourceArrays.contains(false);
    if (anyArray && anyPrimitive && targetIsArray && noTransformation) {
      throw contract("cannot combine an array and a primitive field into an array");
    }
    if (sourceArrays.size() > 1 && anyArray && targetIsArray && noTransformation) {
      throw contract("cannot combine several arrays");
    }
    if (sourceArrays.size() > 1 && noTransformation && !targetIsArray) {
      throw contract("transformation is required to aggregate multiple fields");
    }
  }

  /**
   * Parameter shapes follow {@code AtlasMapInterpreter.processTransformation}, which reads
   * parameters by position and fails the chain build otherwise. Extra parameters of the fixed-arity
   * transformations are dropped there, so they are rejected here instead of being lost silently.
   */
  private static void validateTransformation(Transformation transformation) {
    if (transformation == null) {
      return;
    }
    String name = transformation.name();
    if (name == null || name.isBlank()) {
      throw contract("transformation name is required; supported: " + Mapper2Transformations.SIGNATURES);
    }
    if (!Mapper2Transformations.NAMES.contains(name)) {
      throw unsupportedTransformation(name);
    }
    List<String> parameters = transformation.parameters();
    switch (name) {
      case "defaultValue" -> requireExactly(name, parameters, 1);
      case "formatDateTime" -> requireExactly(name, parameters, 8);
      case "conditional" -> requireExactly(name, parameters, 3);
      case "replaceAll" -> requireExactly(name, parameters, 2);
      case "trim" -> {
        requireExactly(name, parameters, 1);
        String side = parameters.getFirst();
        if (side == null || !Mapper2Transformations.TRIM_SIDES.contains(side)) {
          throw contract("trim side '" + side + "' is unknown; expected left, right or both");
        }
      }
      case "dictionary" -> {
        requireAtLeastOne(name, parameters);
        for (String entry : parameters.subList(1, parameters.size())) {
          if (entry == null || !DICTIONARY_ENTRY.matcher(entry).matches()) {
            throw contract("dictionary entry '" + entry + "' is not an escaped key=value pair");
          }
        }
      }
      // Expression text reaches AtlasMap as it is; only its presence is checked here.
      case "expression" -> requireAtLeastOne(name, parameters);
      default -> throw unsupportedTransformation(name);
    }
  }

  private static IllegalArgumentException unsupportedTransformation(String name) {
    return contract(
        "transformation '" + name + "' is not supported; supported: " + Mapper2Transformations.SIGNATURES);
  }

  private static void requireExactly(String name, List<String> parameters, int expected) {
    if (parameters.size() != expected) {
      throw contract(
          name + " expects " + expected + " parameter(s) but has " + parameters.size());
    }
  }

  private static void requireAtLeastOne(String name, List<String> parameters) {
    if (parameters.isEmpty()) {
      throw contract(name + " expects at least 1 parameter but has 0");
    }
  }

  private static boolean hasConstant(MappingDescriptionDocument captured, String constantId) {
    for (Constant constant : captured.constants()) {
      if (constantId.equals(constant.id())) {
        return true;
      }
    }
    return false;
  }

  private static boolean isArray(DataType type) {
    return type != null && "array".equals(type.name());
  }

  private static IllegalArgumentException contract(String detail) {
    return new IllegalArgumentException(PREFIX + " " + detail);
  }
}
