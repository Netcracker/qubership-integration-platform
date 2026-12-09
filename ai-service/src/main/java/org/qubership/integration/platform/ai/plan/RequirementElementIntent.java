package org.qubership.integration.platform.ai.plan;

import com.fasterxml.jackson.annotation.JsonAlias;
import java.util.List;
import org.qubership.integration.platform.ai.plan.model.PlanProperty;

/** Element realization and requested values attached to an author fact. */
public record RequirementElementIntent(
    String elementRef,
    String elementType,
    Placement placement,
    @NullableCaptureValue String ownerInteractionId,
    @JsonAlias("beforeElementRef")
    @NullableCaptureValue(description = "The next element: this element executes before the successor. For elementRef A and"
        + " successorElementRef B, the required order is A -> B. Null when unspecified or when the elements belong to alternative branches.") String successorElementRef,
    @JsonAlias("afterElementRef")
    @NullableCaptureValue(description = "The preceding element: this element executes after the predecessor. For elementRef A and"
        + " predecessorElementRef B, the required order is B -> A. Null when unspecified or when the elements belong to alternative branches.") String predecessorElementRef,
    @NullableCaptureValue(description = "The containing elementRef when this element is explicitly nested inside a container."
        + " This is structural membership, not execution order. Null when unspecified.") String parentElementRef,
    @NullableCaptureValue(description = "Exact display name explicitly supplied for this element, including an entry trigger or call"
        + " with ANCHOR placement. The interaction participant names the other party, not this element."
        + " Keep the name here even when no properties are requested. Null when the author supplied no element name.") String requestedName,
    List<PlanProperty> requestedProperties,
    List<String> exactValues,
    @NullableCaptureValue(description = "Authority for a requested native script body. Generated code and language hints are"
        + " implementation candidates, not exact author code. The server derives and saves this metadata from retained"
        + " author source; use null on new captures. Submitted metadata cannot override source classification."
        + " VERBATIM_SOURCE_BODY binds the complete original code value, its owner, native key, generation,"
        + " turn, UTF-16 offsets, and encoding; preserve every body character. Never downgrade an author body to generated.")
    RequirementBodyBinding bodyBinding,
    @NullableCaptureValue(description = "Approved mapping intent this mapper-2 hook implements. Set only for"
        + " BEFORE_HOOK and AFTER_HOOK element intents with elementType mapper-2; the named mapping intent stays"
        + " the single source of the hook's rules and frozen schema envelope. Null for standalone elements.")
    String mappingIntentId) {

  public RequirementElementIntent(
      String elementRef, String elementType, Placement placement, String ownerInteractionId,
      String successorElementRef, String predecessorElementRef, String parentElementRef, String requestedName,
      List<PlanProperty> requestedProperties, List<String> exactValues, RequirementBodyBinding bodyBinding) {
    this(elementRef, elementType, placement, ownerInteractionId, successorElementRef, predecessorElementRef,
        parentElementRef, requestedName, requestedProperties, exactValues, bodyBinding, null);
  }

  public RequirementElementIntent(
      String elementRef, String elementType, Placement placement, String ownerInteractionId,
      String successorElementRef, String predecessorElementRef, String parentElementRef, String requestedName,
      List<PlanProperty> requestedProperties, List<String> exactValues) {
    this(elementRef, elementType, placement, ownerInteractionId, successorElementRef, predecessorElementRef,
        parentElementRef, requestedName, requestedProperties, exactValues, null, null);
  }

  public RequirementElementIntent(
      String elementRef,
      String elementType,
      Placement placement,
      String ownerInteractionId,
      String successorElementRef,
      String predecessorElementRef,
      String requestedName,
      List<PlanProperty> requestedProperties,
      List<String> exactValues) {
    this(elementRef, elementType, placement, ownerInteractionId, successorElementRef,
        predecessorElementRef, null, requestedName, requestedProperties, exactValues, null, null);
  }

  public enum Placement { ANCHOR, LOCAL_NODE, BEFORE_HOOK, AFTER_HOOK, CHAIN }
}
