package org.qubership.integration.platform.ai.plan.mapping;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument.Attribute;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument.AttributeReference;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument.MappingAction;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument.MessageSchema;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument.ObjectSchema;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument.ObjectType;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument.StringType;

class Mapper2ContractValidatorPathTest {

  private static final String PARAMETERS = "parameters";
  private static final String END_DATE = "endDate";
  private static final String SUBSCRIPTION_END = "subscriptionEnd";

  @Test
  void acceptsSourcePathThroughParentAttribute() {
    MappingDescriptionDocument captured = document(List.of(
        action(List.of(PARAMETERS, END_DATE), List.of(SUBSCRIPTION_END))));

    assertDoesNotThrow(() -> Mapper2ContractValidator.validatePaths(captured, null));
  }

  @Test
  void rejectsSourcePathRepeatingParentAttribute() {
    MappingDescriptionDocument captured = document(List.of(
        action(List.of(PARAMETERS, PARAMETERS, END_DATE), List.of(SUBSCRIPTION_END))));

    IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
        () -> Mapper2ContractValidator.validatePaths(captured, null));
    assertTrue(error.getMessage().startsWith("Mapping contract:"));
  }

  @Test
  void storedContractAcceptsSourcePathThroughParentAttribute() {
    MappingDescriptionDocument captured = document(List.of(
        action(List.of(PARAMETERS, END_DATE), List.of(SUBSCRIPTION_END))));

    assertDoesNotThrow(() -> Mapper2ContractValidator.validateStored(captured, null));
  }

  @Test
  void storedContractRejectsSourcePathRepeatingParentAttribute() {
    MappingDescriptionDocument captured = document(List.of(
        action(List.of(PARAMETERS, PARAMETERS, END_DATE), List.of(SUBSCRIPTION_END))));

    IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
        () -> Mapper2ContractValidator.validateStored(captured, null));
    assertTrue(error.getMessage().startsWith("Mapping contract:"));
  }

  private static MappingDescriptionDocument document(List<MappingAction> actions) {
    MessageSchema source = new MessageSchema(List.of(), List.of(), objectType(List.of(
        new Attribute(PARAMETERS, PARAMETERS, objectType(List.of(
            new Attribute("startDate", "startDate", new StringType()),
            new Attribute(END_DATE, END_DATE, new StringType()))))
    )));
    MessageSchema target = new MessageSchema(List.of(), List.of(), objectType(List.of(
        new Attribute(SUBSCRIPTION_END, SUBSCRIPTION_END, new StringType()))));
    return new MappingDescriptionDocument(source, target, List.of(), actions);
  }

  private static MappingAction action(List<String> sourcePath, List<String> targetPath) {
    return new MappingAction(
        "action-" + sourcePath.size(),
        List.of(new AttributeReference("body", sourcePath)),
        new AttributeReference("body", targetPath),
        null);
  }

  private static ObjectType objectType(List<Attribute> attributes) {
    return new ObjectType(new ObjectSchema("schema-" + attributes.size(), attributes));
  }
}
