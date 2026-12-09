package org.qubership.integration.platform.ai.chain.edit;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.qubership.integration.platform.ai.schema.ChainElementCatalog;




/**
 * Resolution of the element name a chain-edit capture writes into the catalog type the graph builds.
 * Reads the packaged element index, so these are the names the product ships.
 */
class ChainEditElementTypesTest {

  private final ChainElementCatalog catalog = new ChainElementCatalog(new ObjectMapper());

  @Test
  void resolvesThePaletteNameToTheCatalogType() {
    assertEquals("mapper-2", ChainEditElementTypes.resolve(catalog, "mapper"));
    assertEquals("mapper-2", ChainEditElementTypes.resolve(catalog, "Mapper"));
    assertEquals("script", ChainEditElementTypes.resolve(catalog, "Script"));
  }

  @Test
  void resolvesARetiredNameToTheCurrentFormOfIt() {
    assertEquals("loop-2", ChainEditElementTypes.resolve(catalog, "loop"));
    assertEquals("catch-2", ChainEditElementTypes.resolve(catalog, "Catch"));
  }

  @Test
  void keepsACurrentCatalogTypeAsWritten() {
    assertEquals("mapper-2", ChainEditElementTypes.resolve(catalog, "mapper-2"));
    assertEquals("on-fallback", ChainEditElementTypes.resolve(catalog, "on-fallback"));
  }

  @Test
  void leavesANameTwoCurrentElementsShareForTheOwnershipPolicyToRefuse() {
    assertEquals("On Fallback", ChainEditElementTypes.resolve(catalog, "On Fallback"));
  }

  @Test
  void leavesANameNoCurrentElementMatchesForTheOwnershipPolicyToRefuse() {
    assertEquals("unknown-thing", ChainEditElementTypes.resolve(catalog, "unknown-thing"));
    assertEquals(null, ChainEditElementTypes.resolve(catalog, null));
  }
}
