package org.qubership.integration.platform.ai.plan.mapping;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument.ArrayType;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument.Attribute;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument.CompoundType;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument.MessageSchema;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument.NumberType;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument.ObjectSchema;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument.ObjectType;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument.StringType;

class MappingIdPathsTest {

  @Test
  void namesEachAttributeByTheListHoldingIt() {
    MessageSchema schema =
        new MessageSchema(
            List.of(attribute("trace", "X-Trace")),
            List.of(attribute("correlation", "correlationId")),
            objectType("body", attribute("amount", "amount")));

    assertEquals(
        Map.of(
            "trace", "headers.X-Trace",
            "correlation", "properties.correlationId",
            "amount", "$.amount"),
        MappingIdPaths.idToPath(schema));
  }

  @Test
  void walksNestedObjectsAndArrayItems() {
    Attribute customer =
        new Attribute(
            "customer",
            "customer",
            objectType("customer-body", attribute("customer-id", "id")));
    Attribute items =
        new Attribute("items", "items", new ArrayType(objectType("item-body", attribute("qty", "quantity"))));

    assertEquals(
        Map.of(
            "customer", "$.customer",
            "customer-id", "$.customer.id",
            "items", "$.items",
            "qty", "$.items.quantity"),
        MappingIdPaths.idToPath(
            new MessageSchema(List.of(), List.of(), objectType("body", customer, items))));
  }

  @Test
  void walksEveryAlternativeOfACompoundType() {
    MessageSchema schema =
        new MessageSchema(
            List.of(),
            List.of(),
            new CompoundType(
                "oneOf",
                List.of(
                    objectType("cash", attribute("cash-amount", "amount")),
                    objectType("card", attribute("card-number", "number"))),
                List.of()));

    assertEquals(
        Map.of("cash-amount", "$.amount", "card-number", "$.number"),
        MappingIdPaths.idToPath(schema));
  }

  @Test
  void theSameIdOnTwoSidesResolvesInsideEachSide() {
    MessageSchema source =
        new MessageSchema(List.of(), List.of(), objectType("src", attribute("shared", "orderId"), attribute("amount", "amount")));
    MessageSchema target =
        new MessageSchema(List.of(), List.of(), objectType("tgt", attribute("shared", "orderId")));

    assertEquals(Map.of("shared", "$.orderId", "amount", "$.amount"), MappingIdPaths.idToPath(source));
    assertEquals(Map.of("shared", "$.orderId"), MappingIdPaths.idToPath(target));
  }

  @Test
  void anEmptySideYieldsNoPaths() {
    assertEquals(Map.of(), MappingIdPaths.idToPath(new MessageSchema(List.of(), List.of(), new StringType())));
    assertEquals(Map.of(), MappingIdPaths.idToPath(null));
  }

  private static Attribute attribute(String id, String name) {
    return new Attribute(id, name, new StringType());
  }

  private static ObjectType objectType(String id, Attribute... attributes) {
    return new ObjectType(new ObjectSchema(id, List.of(attributes)));
  }
}
