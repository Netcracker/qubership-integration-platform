package org.qubership.integration.platform.ai.chain.edit;

import java.util.List;
import org.qubership.integration.platform.ai.schema.ChainElementCatalog;

/**
 * Turns the element name an edit capture writes into the catalog type the graph and the pinned
 * compiler package can use.
 *
 * <p>The capture asks for a catalog type and the reader writes what the palette calls the element,
 * so {@code mapper} arrives where the catalog spells {@code mapper-2}. Ownership routing matches
 * that name exactly, which left the request with a refusal no author could act on. Resolution reads
 * the schema-derived element index rather than a hand-written list of spellings.
 */
final class ChainEditElementTypes {

  private ChainEditElementTypes() {}

  /**
   * The name to route by. A name the catalog already knows, newest form, is kept as written. A name
   * matching one current element -- by its display title or as {@code <name>-<digits>} -- becomes
   * that type, so a retired name like {@code loop} lands on the current {@code loop-2} instead of
   * building the deprecated element; the caller logs that substitution instead of dropping it
   * silently. Anything else, including a name several current elements share, comes back unchanged
   * and the pinned package's ownership policy refuses it, exactly as before.
   */
  static String resolve(ChainElementCatalog catalog, String requested) {
    if (catalog == null || requested == null || requested.isBlank()) {
      return requested;
    }
    String wanted = requested.trim();
    if (catalog.isKnown(wanted) && !catalog.isDeprecated(wanted)) {
      return wanted;
    }
    List<String> matches =
        catalog.allTypes().stream()
            .filter(type -> !catalog.isDeprecated(type))
            .filter(type -> matches(catalog, type, wanted))
            .sorted()
            .toList();
    return matches.size() == 1 ? matches.get(0) : wanted;
  }

  private static boolean matches(ChainElementCatalog catalog, String type, String wanted) {
    if (type.equalsIgnoreCase(wanted) || isSuffixedForm(type, wanted)) {
      return true;
    }
    return catalog.title(type).filter(wanted::equalsIgnoreCase).isPresent();
  }

  /** True for {@code loop-2} asked as {@code loop}: the catalog's newest form of the same name. */
  private static boolean isSuffixedForm(String type, String wanted) {
    return type.length() > wanted.length()
        && type.regionMatches(true, 0, wanted, 0, wanted.length())
        && type.substring(wanted.length()).matches("-\\d+");
  }
}
