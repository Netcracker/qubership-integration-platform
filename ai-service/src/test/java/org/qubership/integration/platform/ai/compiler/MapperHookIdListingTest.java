package org.qubership.integration.platform.ai.compiler;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.ai.plan.mapping.MappingExecutionSite;
import org.qubership.integration.platform.ai.plan.model.ChainPlanGraph;
import org.qubership.integration.platform.ai.plan.model.ChainPlanNode;
import org.qubership.integration.platform.ai.plan.model.ChainSection;
import org.qubership.integration.platform.ai.plan.model.PlanProperty;

class MapperHookIdListingTest {

  private final ObjectMapper objectMapper = new ObjectMapper();

  @Test
  void listsAttributeIdsOfAStoredMapper() {
    String listing = MapperHookIdListing.render(graph(mapperNode(mapping())), null, objectMapper);

    assertTrue(listing.contains("mapper-2 attribute ids for map-1"), listing);
    assertTrue(listing.contains("source $.amount: [\"src-amount\"]"), listing);
    assertTrue(listing.contains("source headers.X-Trace: [\"src-trace\"]"), listing);
    assertTrue(listing.contains("target $.total: [\"tgt-total\"]"), listing);
  }

  @Test
  void listsAHookMappingWithItsOwnTarget() {
    String hook =
        """
        {"type":"mapper-2","mappingDescription":%s,"target":{"headers":[],"properties":[],\
        "body":{"name":"object","schema":{"id":"hook-target","attributes":[\
        {"id":"hook-total","name":"total","type":{"name":"string"}}]}}}}
        """
            .formatted(mapping());
    ChainPlanNode call =
        new ChainPlanNode(
            "call-1", "service-call", "Call", null, null, List.of(new PlanProperty("before", hook)));

    String listing = MapperHookIdListing.render(graph(call), Set.of("service-call"), objectMapper);

    assertTrue(listing.contains("mapper-2 attribute ids for call-1 before"), listing);
    assertTrue(listing.contains("target $.total: [\"hook-total\"]"), listing);
    assertFalse(listing.contains("tgt-total"), listing);
  }

  @Test
  void skipsNodesOutsideTheOwnedElementTypesAndUnreadableMappings() {
    String notOwned =
        MapperHookIdListing.render(graph(mapperNode(mapping())), Set.of("script"), objectMapper);
    String unreadable =
        MapperHookIdListing.render(graph(mapperNode("{not json")), null, objectMapper);

    assertTrue(notOwned.isEmpty(), notOwned);
    assertTrue(unreadable.isEmpty(), unreadable);
  }

  @Test
  void namesTheTransformationShapeACaptureNeeds() {
    String listing = MapperHookIdListing.render(graph(mapperNode(mapping())), null, objectMapper);

    org.junit.jupiter.api.Assertions.assertAll(
        () ->
            assertTrue(
                listing.contains(
                    "transformations take {\"name\": ..., \"parameters\": [...]}"),
                listing),
        () -> assertTrue(listing.contains("trim(1 parameter: left|right|both)"), listing),
        () -> assertTrue(listing.contains("formatDateTime(8)"), listing));
  }

  private static ChainPlanGraph graph(ChainPlanNode... nodes) {
    return new ChainPlanGraph("1.0", new ChainSection("Orders", "Orders"), List.of(nodes), List.of());
  }

  private static ChainPlanNode mapperNode(String mappingDescription) {
    return new ChainPlanNode(
        "map-1",
        "mapper-2",
        "Map",
        null,
        null,
        List.of(
            new PlanProperty(MappingExecutionSite.MAPPING_DESCRIPTION_PROPERTY, mappingDescription)));
  }

  private static String mapping() {
    return """
        {"source":{"headers":[{"id":"src-trace","name":"X-Trace","type":{"name":"string"}}],\
        "properties":[],\
        "body":{"name":"object","schema":{"id":"src","attributes":[\
        {"id":"src-amount","name":"amount","type":{"name":"number"}}]}}},\
        "target":{"headers":[],"properties":[],\
        "body":{"name":"object","schema":{"id":"tgt","attributes":[\
        {"id":"tgt-total","name":"total","type":{"name":"number"}}]}}},\
        "constants":[],"actions":[]}
        """;
  }
}
