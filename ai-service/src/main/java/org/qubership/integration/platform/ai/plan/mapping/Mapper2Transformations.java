package org.qubership.integration.platform.ai.plan.mapping;

import java.util.Set;

/**
 * The transformations a mapper-2 mapping may name, exactly as {@code AtlasMapInterpreter} applies
 * them through {@code TransformationType}.
 */
public final class Mapper2Transformations {

  public static final Set<String> NAMES =
      Set.of(
          "defaultValue",
          "formatDateTime",
          "conditional",
          "dictionary",
          "expression",
          "replaceAll",
          "trim");
  public static final Set<String> TRIM_SIDES = Set.of("left", "right", "both");

  /**
   * Every name with the parameter count the interpreter reads by position. Rejections and the
   * listing a capture author reads both quote this line, so a rejected capture can be corrected
   * without another guess at the shape.
   */
  public static final String SIGNATURES =
      """
      trim(1 parameter: left|right|both), defaultValue(1), conditional(3), replaceAll(2), \
      formatDateTime(8), dictionary(1 or more), expression(1 or more)""";

  private Mapper2Transformations() {}
}
