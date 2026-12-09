package org.qubership.integration.platform.ai.plan.mapping;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument.AttributeReference;
import org.qubership.integration.platform.ai.plan.mapping.atlas.MappingDescriptionDocument.ElementReference;
import org.qubership.integration.platform.ai.schema.DeterministicElementSchemaService;

/**
 * Round trip for mappers exported by the product. Every document must parse into the ai-service model
 * and pass the mapping contract, so a validator change cannot reject a mapper a running chain already
 * stores. The product JSON Schema of the property is checked too, except for two shapes the product
 * itself writes and its own schema rejects; those are pinned by name below.
 */
class Mapper2CorpusRoundTripTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String CORPUS = "mapper2-corpus";
  private static final String ELEMENT_TYPE = "mapper-2";
  private static final String PROPERTY = "mappingDescription";

  private final DeterministicElementSchemaService schemaService =
      DeterministicElementSchemaService.createForUnitTests(MAPPER);

  @Test
  void corpusIsAvailable() throws Exception {
    assertFalse(corpus().isEmpty(), "no mapper-2 documents under " + CORPUS);
  }

  @Test
  void everyStoredMapperParsesAndPassesTheMappingContract() throws Exception {
    for (Path document : corpus()) {
      MappingDescriptionDocument parsed = read(document);
      assertDoesNotThrow(
          () -> Mapper2ContractValidator.validateStored(parsed, null), document.toString());
    }
  }

  @Test
  void everyStoredMapperMatchesTheProductSchemaApartFromThePinnedShapes() throws Exception {
    for (Path document : corpus()) {
      List<JsonNode> issues =
          schemaService.capturePropertyIssues(
              ELEMENT_TYPE, PROPERTY, withoutPinnedShapes(MAPPER.readTree(document.toFile())));
      assertTrue(issues.isEmpty(), document + " breaks the product schema: " + summarize(issues));
    }
  }

  /**
   * The mapper UI stores XML namespaces as an array under {@code metadata}, while the mapper
   * description schema types every metadata value as a string. Drop this once the schema accepts the
   * value the product writes.
   */
  @Test
  void productSchemaRejectsTheXmlNamespaceMetadataThatTheProductWrites() throws Exception {
    List<JsonNode> issues = schemaIssuesOf("json-to-xml.json");

    assertTrue(
        issues.stream()
            .anyMatch(
                issue ->
                    "type".equals(issue.path("code").asText())
                        && issue.path("path").asText().endsWith("/metadata/xmlNamespaces")),
        issues.toString());
  }

  /**
   * A {@code currentDateTime} constant stores null for the input format it does not use, while the
   * schema types every generator parameter as a string. Drop this once the schema allows null.
   */
  @Test
  void productSchemaRejectsTheNullGeneratorParameterThatTheProductWrites() throws Exception {
    List<JsonNode> issues = schemaIssuesOf("dictionary-and-expression.json");

    assertTrue(
        issues.stream()
            .anyMatch(
                issue ->
                    "type".equals(issue.path("code").asText())
                        && issue.path("path").asText().endsWith("/generator/parameters/0")),
        issues.toString());
  }

  @Test
  void corpusCoversTheTransformationsTheContractChecks() throws Exception {
    List<String> names = new ArrayList<>();
    for (MappingDescriptionDocument document : documents()) {
      document.actions().forEach(action -> {
        if (action.transformation() != null) {
          names.add(action.transformation().name());
        }
      });
    }
    assertTrue(
        names.containsAll(List.of("conditional", "defaultValue", "dictionary", "expression")),
        names.toString());
  }

  @Test
  void corpusCoversHeaderAndPropertySources() throws Exception {
    List<String> kinds = new ArrayList<>();
    for (MappingDescriptionDocument document : documents()) {
      for (var action : document.actions()) {
        for (ElementReference source : action.sources()) {
          if (source instanceof AttributeReference reference) {
            kinds.add(reference.kind());
          }
        }
      }
    }
    assertTrue(kinds.contains("header"), kinds.toString());
    assertTrue(kinds.contains("property"), kinds.toString());
  }

  private List<JsonNode> schemaIssuesOf(String name) throws Exception {
    JsonNode stored =
        MAPPER.readTree(
            corpus().stream()
                .filter(path -> path.getFileName().toString().equals(name))
                .findFirst()
                .orElseThrow()
                .toFile());
    return schemaService.capturePropertyIssues(ELEMENT_TYPE, PROPERTY, stored);
  }

  private static JsonNode withoutPinnedShapes(JsonNode stored) {
    JsonNode copy = stored.deepCopy();
    dropNonStringMetadata(copy);
    for (JsonNode constant : copy.path("constants")) {
      JsonNode parameters = constant.path("valueSupplier").path("generator").path("parameters");
      if (!parameters.isArray()) {
        continue;
      }
      ArrayNode entries = (ArrayNode) parameters;
      for (int index = 0; index < entries.size(); index++) {
        if (entries.get(index).isNull()) {
          entries.set(index, MAPPER.getNodeFactory().textNode(""));
        }
      }
    }
    return copy;
  }

  private static void dropNonStringMetadata(JsonNode node) {
    if (node.isObject()) {
      ObjectNode object = (ObjectNode) node;
      JsonNode metadata = object.get("metadata");
      if (metadata != null && metadata.isObject()) {
        List<String> nonStrings = new ArrayList<>();
        metadata.properties()
            .forEach(entry -> {
              if (!entry.getValue().isTextual()) {
                nonStrings.add(entry.getKey());
              }
            });
        nonStrings.forEach(name -> ((ObjectNode) metadata).remove(name));
      }
      object.properties().forEach(entry -> dropNonStringMetadata(entry.getValue()));
    } else if (node.isArray()) {
      node.forEach(Mapper2CorpusRoundTripTest::dropNonStringMetadata);
    }
  }

  private static String summarize(List<JsonNode> issues) {
    List<String> lines = new ArrayList<>();
    issues.forEach(issue -> lines.add(issue.path("code").asText() + " " + issue.path("path")));
    return lines.toString();
  }

  private static List<MappingDescriptionDocument> documents() throws Exception {
    List<MappingDescriptionDocument> documents = new ArrayList<>();
    for (Path document : corpus()) {
      documents.add(read(document));
    }
    return documents;
  }

  private static MappingDescriptionDocument read(Path document) throws IOException {
    return MAPPER.readValue(document.toFile(), MappingDescriptionDocument.class);
  }

  private static List<Path> corpus() throws IOException, URISyntaxException {
    Path directory =
        Paths.get(Mapper2CorpusRoundTripTest.class.getResource("/" + CORPUS).toURI());
    try (Stream<Path> files = Files.list(directory)) {
      return files.filter(path -> path.toString().endsWith(".json"))
          .sorted(Comparator.comparing(Path::getFileName))
          .toList();
    }
  }
}
