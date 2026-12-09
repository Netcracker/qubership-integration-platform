package org.qubership.integration.platform.ai.plan.mapping;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument.Attribute;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument.AttributeReference;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument.CompoundType;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument.Constant;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument.ConstantReference;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument.ElementReference;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument.GivenValue;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument.MappingAction;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument.MessageSchema;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument.ObjectSchema;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument.ObjectType;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument.StringType;
import org.qubership.integration.platform.ai.plan.mapping.envelope.JsonSchemaMessageSchemaFactory;
import org.qubership.integration.platform.ai.plan.mapping.envelope.MappingEnvelope;
import org.qubership.integration.platform.ai.plan.mapping.schema.MappingSchemaSide;
import org.qubership.integration.platform.ai.qipknowledge.artifact.MappingPort;

class Mapper2ContractValidatorTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private MappingEnvelope envelope;
  private MappingEnvelope arrayEnvelope;

  @BeforeEach
  void setUp() throws Exception {
    envelope = envelopeFrom(orderSchema(), orderSchema());
    arrayEnvelope = envelopeFrom(arraySourceSchema(), arrayTargetSchema());
  }

  @Test
  void unknownTransformationFails() {
    MappingDescriptionDocument captured =
        identityCapture(envelope)
            .withActions(List.of(identityAction(envelope).withTransformation("shout", List.of())));
    IllegalArgumentException ex =
        assertThrows(
            IllegalArgumentException.class,
            () -> Mapper2ContractValidator.validate(envelope, captured));
    assertTrue(
        ex.getMessage().startsWith("Mapping contract: transformation 'shout' is not supported"),
        ex.getMessage());
    assertTrue(ex.getMessage().contains("trim(1 parameter: left|right|both)"), ex.getMessage());
  }

  @Test
  void transformationWithoutANameNamesTheMissingName() {
    MappingAction trimWithoutName =
        identityAction(envelope).withTransformation(null, List.of("both"));
    MappingDescriptionDocument captured =
        identityCapture(envelope).withActions(List.of(trimWithoutName));
    IllegalArgumentException ex =
        assertThrows(
            IllegalArgumentException.class,
            () -> Mapper2ContractValidator.validate(envelope, captured));
    assertTrue(
        ex.getMessage().startsWith("Mapping contract: transformation name is required"),
        ex.getMessage());
    assertTrue(ex.getMessage().contains("defaultValue(1)"), ex.getMessage());
  }

  @Test
  void danglingConstantIdFails() {
    MappingDescriptionDocument captured =
        identityCapture(envelope).withActions(List.of(constantAction("missing-const", envelope)));
    IllegalArgumentException ex =
        assertThrows(
            IllegalArgumentException.class,
            () -> Mapper2ContractValidator.validate(envelope, captured));
    assertTrue(ex.getMessage().startsWith("Mapping contract:"));
  }

  @Test
  void identityCopyOnEnvelopePasses() {
    Mapper2ContractValidator.validate(envelope, identityCapture(envelope));
  }

  @Test
  void arrayAndPrimitiveIntoArrayWithoutTransformationFails() {
    MappingDescriptionDocument captured =
        arrayEnvelopeCapture().withActions(List.of(arrayPlusPrimitiveAction()));
    IllegalArgumentException ex =
        assertThrows(
            IllegalArgumentException.class,
            () -> Mapper2ContractValidator.validate(arrayEnvelope, captured));
    assertTrue(ex.getMessage().startsWith("Mapping contract:"));
  }

  @Test
  void emptySourcesFail() {
    MappingDescriptionDocument captured =
        identityCapture(envelope)
            .withActions(
                List.of(
                    new MappingAction(
                        "action-empty", List.of(), attributeRef(envelope, "$.orderId"), null)));
    assertContractFails(envelope, captured);
  }

  @Test
  void nullTargetFails() {
    MappingDescriptionDocument captured =
        identityCapture(envelope)
            .withActions(
                List.of(
                    new MappingAction(
                        "action-null-target",
                        List.of(attributeRef(envelope, "$.orderId")),
                        null,
                        null)));
    assertContractFails(envelope, captured);
  }

  @Test
  void missingAttributeIdFails() {
    MappingDescriptionDocument captured =
        identityCapture(envelope)
            .withActions(
                List.of(
                    new MappingAction(
                        "action-missing-attr",
                        List.of(new AttributeReference("body", List.of("missing-attr-id"))),
                        attributeRef(envelope, "$.orderId"),
                        null)));
    assertContractFails(envelope, captured);
  }

  @Test
  void severalArraysToArrayWithoutTransformationFails() {
    MappingDescriptionDocument captured =
        arrayEnvelopeCapture().withActions(List.of(severalArraysAction()));
    assertContractFails(arrayEnvelope, captured);
  }

  @Test
  void manyPrimitivesToNonArrayWithoutTransformationFails() {
    MappingDescriptionDocument captured =
        arrayEnvelopeCapture().withActions(List.of(manyPrimitivesToNameAction()));
    assertContractFails(arrayEnvelope, captured);
  }

  @Test
  void trimRequiresTheSideParameter() {
    assertTransformationFails("trim", List.of());
    assertTransformationFails("trim", List.of("center"));
    assertTransformationPasses("trim", List.of("both"));
  }

  @Test
  void formatDateTimeRequiresEightParameters() {
    assertTransformationFails("formatDateTime", List.of("yyyy-MM-dd", "dd-MM-yyyy"));
    assertTransformationFails(
        "formatDateTime",
        List.of("true", "yyyy-MM-dd", "dd-MM-yyyy", "UTC", "false", "en", "GG", "yyyy", "extra"));
    assertTransformationPasses(
        "formatDateTime",
        List.of("true", "yyyy-MM-dd", "dd-MM-yyyy", "UTC", "false", "en", "GG", "yyyy"));
  }

  @Test
  void conditionalRequiresThreeParameters() {
    assertTransformationFails("conditional", List.of("$.flag", "NEW"));
    assertTransformationPasses("conditional", List.of("$.total > 1000", "NEW", "OPEN"));
  }

  @Test
  void replaceAllRequiresTwoParameters() {
    assertTransformationFails("replaceAll", List.of("-"));
    assertTransformationPasses("replaceAll", List.of("-", ""));
  }

  // The first dictionary parameter is the default value; the interpreter parses every later one.
  @Test
  void dictionaryRequiresDefaultAndParsableEntries() {
    assertTransformationFails("dictionary", List.of());
    assertTransformationPasses("dictionary", List.of("UNKNOWN"));
    assertTransformationPasses("dictionary", List.of("UNKNOWN", "NEW=1", "OLD=0"));
    IllegalArgumentException ex =
        assertThrows(
            IllegalArgumentException.class,
            () -> assertTransformationPasses("dictionary", List.of("UNKNOWN", "NEW 1")));
    assertTrue(ex.getMessage().contains("escaped key=value pair"), ex.getMessage());
  }

  @Test
  void expressionRequiresOneParameter() {
    assertTransformationFails("expression", List.of());
    assertTransformationPasses("expression", List.of("$.amount + 1"));
  }

  @Test
  void defaultValueRequiresOneParameter() {
    MappingDescriptionDocument captured =
        identityCapture(envelope)
            .withActions(
                List.of(identityAction(envelope).withTransformation("defaultValue", List.of())));
    assertContractFails(envelope, captured);
    assertDoesNotThrow(
        () ->
            Mapper2ContractValidator.validate(
                envelope,
                identityCapture(envelope)
                    .withActions(
                        List.of(
                            identityAction(envelope)
                                .withTransformation("defaultValue", List.of("N/A"))))));
  }

  @Test
  void declaredConstantSourcePasses() {
    Constant constant =
        new Constant("status-const", "status", new StringType(), new GivenValue("OPEN"));
    MappingDescriptionDocument captured =
        new MappingDescriptionDocument(
            envelope.source(),
            envelope.target(),
            List.of(constant),
            List.of(constantAction("status-const", envelope)));
    Mapper2ContractValidator.validate(envelope, captured);
  }

  @Test
  void nestedIdUnderAPrimitiveFails() {
    AttributeReference orderId = attributeRef(envelope, "$.orderId");
    List<String> path = new ArrayList<>(orderId.path());
    path.add("deeper");

    MappingDescriptionDocument captured =
        identityCapture(envelope)
            .withActions(
                List.of(
                    new MappingAction(
                        "action-nested",
                        List.of(new AttributeReference("body", path)),
                        orderId,
                        null)));

    IllegalArgumentException ex =
        assertThrows(
            IllegalArgumentException.class,
            () -> Mapper2ContractValidator.validate(envelope, captured));
    assertTrue(ex.getMessage().contains("not a child of the path above it"), ex.getMessage());
  }

  @Test
  void attributeKindMustNameTheListHoldingTheId() {
    MappingEnvelope sides = envelopeWithSides();
    MappingDescriptionDocument captured =
        new MappingDescriptionDocument(
            sides.source(),
            sides.target(),
            List.of(),
            List.of(
                action(
                    List.of(new AttributeReference("header", List.of("src-amount"))),
                    new AttributeReference("body", List.of("tgt-amount")))));

    IllegalArgumentException ex =
        assertThrows(
            IllegalArgumentException.class,
            () -> Mapper2ContractValidator.validate(sides, captured));
    assertTrue(ex.getMessage().contains("is not a header attribute"), ex.getMessage());
  }

  @Test
  void missingAttributeKindFails() {
    MappingEnvelope sides = envelopeWithSides();
    MappingDescriptionDocument captured =
        new MappingDescriptionDocument(
            sides.source(),
            sides.target(),
            List.of(),
            List.of(
                action(
                    List.of(new AttributeReference(null, List.of("src-amount"))),
                    new AttributeReference("body", List.of("tgt-amount")))));

    IllegalArgumentException ex =
        assertThrows(
            IllegalArgumentException.class,
            () -> Mapper2ContractValidator.validate(sides, captured));
    assertTrue(ex.getMessage().contains("kind"), ex.getMessage());
  }

  @Test
  void headerAndPropertySourcesResolveInTheirOwnList() {
    MappingEnvelope sides = envelopeWithSides();
    MappingDescriptionDocument captured =
        new MappingDescriptionDocument(
            sides.source(),
            sides.target(),
            List.of(),
            List.of(
                action(
                    List.of(new AttributeReference("header", List.of("src-trace"))),
                    new AttributeReference("header", List.of("tgt-trace"))),
                action(
                    List.of(new AttributeReference("property", List.of("src-correlation"))),
                    new AttributeReference("property", List.of("tgt-correlation"))),
                action(
                    List.of(new AttributeReference("body", List.of("src-customer", "src-id"))),
                    new AttributeReference("body", List.of("tgt-amount")))));

    Mapper2ContractValidator.validate(sides, captured);
  }

  @Test
  void anIdFromTheOtherSideIsNotAValidSource() {
    MappingEnvelope sides = envelopeWithSides();
    MappingDescriptionDocument captured =
        new MappingDescriptionDocument(
            sides.source(),
            sides.target(),
            List.of(),
            List.of(
                action(
                    List.of(new AttributeReference("body", List.of("tgt-amount"))),
                    new AttributeReference("body", List.of("tgt-amount")))));

    IllegalArgumentException ex =
        assertThrows(
            IllegalArgumentException.class,
            () -> Mapper2ContractValidator.validate(sides, captured));
    assertTrue(ex.getMessage().contains("is not a body attribute"), ex.getMessage());
  }

  // Attribute ids of the two sides may repeat; each side must still resolve inside its own schema.
  @Test
  void theSameIdOnBothSidesResolvesInsideItsOwnSide() {
    MessageSchema source =
        bodySchema(attribute("shared-id", "amount"), attribute("src-only", "note"));
    MessageSchema target =
        bodySchema(attribute("shared-id", "total"), attribute("tgt-only", "comment"));
    MappingEnvelope shared = new MappingEnvelope(source, target, Map.of(), "digest");
    MappingDescriptionDocument captured =
        new MappingDescriptionDocument(
            source,
            target,
            List.of(),
            List.of(
                action(
                    List.of(new AttributeReference("body", List.of("shared-id"))),
                    new AttributeReference("body", List.of("shared-id")))));

    Mapper2ContractValidator.validate(shared, captured);
  }

  // The mapper editor keeps every alternative of a compound type, so an id inside one resolves.
  @Test
  void anAttributeInsideACompoundAlternativeResolves() {
    MessageSchema source = bodySchema(attribute("src-amount", "amount"));
    MessageSchema target =
        compoundTarget(attribute("tgt-amount", "amount"), attribute("tgt-card", "number"));
    MappingEnvelope envelope = new MappingEnvelope(source, target, Map.of(), "digest");

    Mapper2ContractValidator.validate(
        envelope, copyToTarget(source, target, "src-amount", "tgt-amount"));
  }

  @Test
  void anIdOutsideEveryCompoundAlternativeFails() {
    MessageSchema source = bodySchema(attribute("src-amount", "amount"));
    MessageSchema target =
        compoundTarget(attribute("tgt-amount", "amount"), attribute("tgt-card", "number"));
    MappingEnvelope envelope = new MappingEnvelope(source, target, Map.of(), "digest");
    MappingDescriptionDocument captured = copyToTarget(source, target, "src-amount", "tgt-missing");

    IllegalArgumentException ex =
        assertThrows(
            IllegalArgumentException.class,
            () -> Mapper2ContractValidator.validate(envelope, captured));
    assertTrue(ex.getMessage().contains("is not a body attribute"), ex.getMessage());
  }

  private static MessageSchema compoundTarget(Attribute first, Attribute second) {
    return new MessageSchema(
        List.of(),
        List.of(),
        new CompoundType(
            "oneOf",
            List.of(
                new ObjectType(new ObjectSchema("cash", List.of(first))),
                new ObjectType(new ObjectSchema("card", List.of(second)))),
            List.of()));
  }

  private static MappingDescriptionDocument copyToTarget(
      MessageSchema source, MessageSchema target, String sourceId, String targetId) {
    return new MappingDescriptionDocument(
        source,
        target,
        List.of(),
        List.of(
            action(
                List.of(new AttributeReference("body", List.of(sourceId))),
                new AttributeReference("body", List.of(targetId)))));
  }

  @Test
  void duplicateAttributeIdInOneSchemaFails() {
    MessageSchema source =
        bodySchema(attribute("twin", "amount"), attribute("twin", "total"));
    MessageSchema target = bodySchema(attribute("tgt-amount", "amount"));
    MappingEnvelope envelope = new MappingEnvelope(source, target, Map.of(), "digest");
    MappingDescriptionDocument captured =
        new MappingDescriptionDocument(
            source,
            target,
            List.of(),
            List.of(
                action(
                    List.of(new AttributeReference("body", List.of("twin"))),
                    new AttributeReference("body", List.of("tgt-amount")))));

    IllegalArgumentException ex =
        assertThrows(
            IllegalArgumentException.class,
            () -> Mapper2ContractValidator.validate(envelope, captured));
    assertTrue(ex.getMessage().contains("declares attribute id 'twin' twice"), ex.getMessage());
  }

  @Test
  void duplicateConstantIdFails() {
    MappingEnvelope sides = envelopeWithSides();
    MappingDescriptionDocument captured =
        new MappingDescriptionDocument(
            sides.source(),
            sides.target(),
            List.of(
                new Constant("twin-const", "first", new StringType(), new GivenValue("A")),
                new Constant("twin-const", "second", new StringType(), new GivenValue("B"))),
            List.of(
                action(
                    List.of(new ConstantReference("twin-const")),
                    new AttributeReference("body", List.of("tgt-amount")))));

    IllegalArgumentException ex =
        assertThrows(
            IllegalArgumentException.class,
            () -> Mapper2ContractValidator.validate(sides, captured));
    assertTrue(ex.getMessage().contains("constant id 'twin-const' is declared twice"),
        ex.getMessage());
  }

  @Test
  void storedContractValidatesItsOwnSchemas() {
    assertDoesNotThrow(
        () -> Mapper2ContractValidator.validateStored(identityCapture(envelope), null));

    MappingDescriptionDocument dangling =
        new MappingDescriptionDocument(
            envelope.source(),
            envelope.target(),
            List.of(),
            List.of(
                new MappingAction(
                    "action-missing-attr",
                    List.of(new AttributeReference("body", List.of("missing-id"))),
                    attributeRef(envelope, "$.orderId"),
                    null)));

    IllegalArgumentException ex =
        assertThrows(
            IllegalArgumentException.class,
            () -> Mapper2ContractValidator.validateStored(dangling, null));
    assertTrue(ex.getMessage().startsWith("Mapping contract:"), ex.getMessage());
  }

  @Test
  void storedContractRejectsAMappingWithoutSchemas() {
    MappingDescriptionDocument schemaless =
        new MappingDescriptionDocument(
            null, null, List.of(), List.of(identityAction(envelope)));

    IllegalArgumentException ex =
        assertThrows(
            IllegalArgumentException.class,
            () -> Mapper2ContractValidator.validateStored(schemaless, null));
    assertTrue(ex.getMessage().contains("source and target schemas"), ex.getMessage());
  }

  @Test
  void twoActionsWritingTheSameTargetNameThatTarget() {
    MessageSchema source = bodySchema(attribute("src-amount", "amount"), attribute("src-total", "total"));
    MessageSchema target = bodySchema(attribute("tgt-amount", "amount"));
    MappingDescriptionDocument captured =
        new MappingDescriptionDocument(
            source,
            target,
            List.of(),
            List.of(
                new MappingAction(
                    "action-amount",
                    List.of(new AttributeReference("body", List.of("src-amount"))),
                    new AttributeReference("body", List.of("tgt-amount")),
                    null),
                new MappingAction(
                    "action-total",
                    List.of(new AttributeReference("body", List.of("src-total"))),
                    new AttributeReference("body", List.of("tgt-amount")),
                    null)));

    IllegalArgumentException ex =
        assertThrows(
            IllegalArgumentException.class,
            () -> Mapper2ContractValidator.validate(
                new MappingEnvelope(source, target, Map.of(), "digest"), captured));
    assertTrue(
        ex.getMessage().startsWith("Mapping contract: target body tgt-amount is written by two actions"),
        ex.getMessage());
  }

  @Test
  void twoActionsWritingTheSameNestedTargetAreRefused() {
    MappingEnvelope sides = nestedTargetEnvelope();
    MappingDescriptionDocument captured =
        new MappingDescriptionDocument(
            sides.source(),
            sides.target(),
            List.of(),
            List.of(
                new MappingAction(
                    "action-id",
                    List.of(new AttributeReference("body", List.of("src-id"))),
                    new AttributeReference("body", List.of("tgt-customer", "tgt-id")),
                    null),
                new MappingAction(
                    "action-name",
                    List.of(new AttributeReference("body", List.of("src-name"))),
                    new AttributeReference("body", List.of("tgt-customer", "tgt-id")),
                    null)));

    IllegalArgumentException ex =
        assertThrows(
            IllegalArgumentException.class,
            () -> Mapper2ContractValidator.validate(sides, captured));
    assertTrue(
        ex.getMessage().contains("target body tgt-customer/tgt-id is written by two actions"),
        ex.getMessage());
  }

  @Test
  void oneActionPerTargetPasses() {
    MappingEnvelope sides = nestedTargetEnvelope();
    MappingDescriptionDocument captured =
        new MappingDescriptionDocument(
            sides.source(),
            sides.target(),
            List.of(),
            List.of(
                new MappingAction(
                    "action-amount",
                    List.of(new AttributeReference("body", List.of("src-amount"))),
                    new AttributeReference("body", List.of("tgt-amount")),
                    null),
                new MappingAction(
                    "action-customer",
                    List.of(new AttributeReference("body", List.of("src-name"))),
                    new AttributeReference("body", List.of("tgt-customer", "tgt-id")),
                    null)));

    Mapper2ContractValidator.validate(sides, captured);
  }

  /** A target with a top-level attribute and one nested inside an object. */
  private static MappingEnvelope nestedTargetEnvelope() {
    MessageSchema source =
        bodySchema(
            attribute("src-amount", "amount"),
            attribute("src-id", "id"),
            attribute("src-name", "name"));
    MessageSchema target =
        new MessageSchema(
            List.of(),
            List.of(),
            new ObjectType(
                new ObjectSchema(
                    "tgt-body",
                    List.of(
                        attribute("tgt-amount", "amount"),
                        new Attribute(
                            "tgt-customer",
                            "customer",
                            new ObjectType(
                                new ObjectSchema(
                                    "tgt-customer-body", List.of(attribute("tgt-id", "id")))))))));
    return new MappingEnvelope(source, target, Map.of(), "digest");
  }

  private static void assertContractFails(
      MappingEnvelope envelope, MappingDescriptionDocument captured) {
    IllegalArgumentException ex =
        assertThrows(
            IllegalArgumentException.class,
            () -> Mapper2ContractValidator.validate(envelope, captured));
    assertTrue(ex.getMessage().startsWith("Mapping contract:"));
  }

  private void assertTransformationPasses(String name, List<String> parameters) {
    Mapper2ContractValidator.validate(
        envelope,
        identityCapture(envelope)
            .withActions(List.of(identityAction(envelope).withTransformation(name, parameters))));
  }

  private void assertTransformationFails(String name, List<String> parameters) {
    IllegalArgumentException ex =
        assertThrows(
            IllegalArgumentException.class, () -> assertTransformationPasses(name, parameters));
    assertTrue(ex.getMessage().contains(name), ex.getMessage());
  }

  private static MappingAction action(List<ElementReference> sources, AttributeReference target) {
    return new MappingAction("action-1", sources, target, null);
  }

  private static Attribute attribute(String id, String name) {
    return new Attribute(id, name, new StringType());
  }

  private static MessageSchema bodySchema(Attribute... attributes) {
    return new MessageSchema(
        List.of(), List.of(), new ObjectType(new ObjectSchema("body", List.of(attributes))));
  }

  /** A schema that fills all three attribute lists, with a nested object in the body. */
  private static MappingEnvelope envelopeWithSides() {
    MessageSchema source =
        new MessageSchema(
            List.of(new Attribute("src-trace", "X-Trace", new StringType())),
            List.of(new Attribute("src-correlation", "correlationId", new StringType())),
            new ObjectType(
                new ObjectSchema(
                    "src-body",
                    List.of(
                        attribute("src-amount", "amount"),
                        new Attribute(
                            "src-customer",
                            "customer",
                            new ObjectType(
                                new ObjectSchema(
                                    "src-customer-schema",
                                    List.of(attribute("src-id", "id")))))))));
    MessageSchema target =
        new MessageSchema(
            List.of(new Attribute("tgt-trace", "X-Trace", new StringType())),
            List.of(new Attribute("tgt-correlation", "correlationId", new StringType())),
            new ObjectType(
                new ObjectSchema("tgt-body", List.of(attribute("tgt-amount", "amount")))));
    return new MappingEnvelope(source, target, Map.of(), "digest");
  }

  private static MappingDescriptionDocument identityCapture(MappingEnvelope envelope) {
    return new MappingDescriptionDocument(
        envelope.source(), envelope.target(), List.of(), List.of(identityAction(envelope)));
  }

  private static MappingAction identityAction(MappingEnvelope envelope) {
    return new MappingAction(
        "action-order-id",
        List.of(attributeRef(envelope, "$.orderId")),
        attributeRef(envelope, "$.orderId"),
        null);
  }

  private static MappingAction constantAction(String constantId, MappingEnvelope envelope) {
    return new MappingAction(
        "action-const",
        List.of(new ConstantReference(constantId)),
        attributeRef(envelope, "$.orderId"),
        null);
  }

  private MappingDescriptionDocument arrayEnvelopeCapture() {
    return new MappingDescriptionDocument(
        arrayEnvelope.source(),
        arrayEnvelope.target(),
        List.of(),
        List.of(arrayPlusPrimitiveAction()));
  }

  private MappingAction arrayPlusPrimitiveAction() {
    return new MappingAction(
        "action-array-plus-primitive",
        List.of(attributeRef(arrayEnvelope, "$.items"), attributeRef(arrayEnvelope, "$.label")),
        attributeRef(arrayEnvelope, "$.items"),
        null);
  }

  private MappingAction severalArraysAction() {
    return new MappingAction(
        "action-several-arrays",
        List.of(attributeRef(arrayEnvelope, "$.items"), attributeRef(arrayEnvelope, "$.tags")),
        attributeRef(arrayEnvelope, "$.items"),
        null);
  }

  private MappingAction manyPrimitivesToNameAction() {
    return new MappingAction(
        "action-many-primitives",
        List.of(attributeRef(arrayEnvelope, "$.label"), attributeRef(arrayEnvelope, "$.title")),
        attributeRef(arrayEnvelope, "$.name"),
        null);
  }

  private static AttributeReference attributeRef(MappingEnvelope envelope, String jsonPath) {
    List<String> pathIds = new ArrayList<>();
    for (Map.Entry<String, String> entry : envelope.idToPath().entrySet()) {
      if (jsonPath.equals(entry.getValue())) {
        pathIds.add(entry.getKey());
      }
    }
    if (pathIds.isEmpty()) {
      throw new IllegalStateException("No Task 6 attribute id for " + jsonPath);
    }
    return new AttributeReference("body", pathIds);
  }

  private static MappingEnvelope envelopeFrom(String sourceSchema, String targetSchema)
      throws Exception {
    return new JsonSchemaMessageSchemaFactory(MAPPER)
        .fromSides(
            side("trigger-http", MappingPort.OUTPUT, MAPPER.readTree(sourceSchema)),
            side("call-1", MappingPort.REQUEST, MAPPER.readTree(targetSchema)));
  }

  private static MappingSchemaSide side(
      String serviceCallId, MappingPort direction, JsonNode schema) {
    return new MappingSchemaSide(
        "1",
        serviceCallId,
        "op-1",
        direction,
        "application/json",
        null,
        "sha-test",
        "test-provenance",
        schema);
  }

  private static String orderSchema() {
    return """
        {
          "type": "object",
          "properties": { "orderId": { "type": "string" } },
          "required": ["orderId"]
        }
        """;
  }

  private static String arraySourceSchema() {
    return """
        {
          "type": "object",
          "properties": {
            "items": { "type": "array", "items": { "type": "string" } },
            "tags": { "type": "array", "items": { "type": "string" } },
            "label": { "type": "string" },
            "title": { "type": "string" }
          }
        }
        """;
  }

  private static String arrayTargetSchema() {
    return """
        {
          "type": "object",
          "properties": {
            "items": { "type": "array", "items": { "type": "string" } },
            "name": { "type": "string" }
          }
        }
        """;
  }
}
