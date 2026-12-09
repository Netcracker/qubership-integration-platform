package org.qubership.integration.platform.ai.llm.scenario;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.jboss.logging.Logger;
import org.qubership.integration.platform.ai.chat.conversation.ConversationService;
import org.qubership.integration.platform.ai.compiler.CompilerSkillDocument;
import org.qubership.integration.platform.ai.compiler.CompilerSkillDocumentService;
import org.qubership.integration.platform.ai.compiler.addon.AddonPromptMaterialStripper;
import org.qubership.integration.platform.ai.compiler.addon.CompilerSkillAddonContext;
import org.qubership.integration.platform.ai.compiler.addon.CompilerSkillAddonDocument;
import org.qubership.integration.platform.ai.compiler.addon.CompilerSkillAddonRepository;
import org.qubership.integration.platform.ai.llm.qute.QuteUserMessageEscaping;
import org.qubership.integration.platform.ai.plan.RequirementCaptureProjection;
import org.qubership.integration.platform.ai.plan.RequirementDraft;
import org.qubership.integration.platform.ai.plan.RequirementDraftStore;
import org.qubership.integration.platform.ai.plan.RequirementDraftTool;
import org.qubership.integration.platform.ai.productpipeline.recovery.RequirementRecoveryLadder;
import org.qubership.integration.platform.ai.qipknowledge.artifact.RequirementFlow;

/**
 * Builds the gather-agent user message for both the legacy GATHER_REQUIREMENTS scenario and the
 * product CREATE requirement-discovery capability. Wraps the raw user text with the brainstorming
 * process skill and ai-service addon so READY_FOR_PLAN captures include explicit facts.
 */
@ApplicationScoped
public class GatherRequirementsPromptBuilder {

  private static final Logger LOG = Logger.getLogger(GatherRequirementsPromptBuilder.class);
  private static final ObjectMapper DRAFT_MAPPER = new ObjectMapper().findAndRegisterModules();

  private final CompilerSkillDocumentService skillDocumentService;
  private final CompilerSkillAddonRepository addonRepository;
  private final RequirementDraftStore draftStore;
  private final ConversationService conversationService;
  @Inject org.qubership.integration.platform.ai.plan.UploadedSpecOperations uploadedSpecs;
  @Inject org.qubership.integration.platform.ai.chat.decision.PolicyChoiceSelection policyChoices;

  @Inject
  public GatherRequirementsPromptBuilder(
      CompilerSkillDocumentService skillDocumentService,
      CompilerSkillAddonRepository addonRepository,
      RequirementDraftStore draftStore,
      ConversationService conversationService) {
    this.skillDocumentService = skillDocumentService;
    this.addonRepository = addonRepository;
    this.draftStore = draftStore;
    this.conversationService = conversationService;
  }

  public GatherRequirementsPromptBuilder(
      CompilerSkillDocumentService skillDocumentService,
      CompilerSkillAddonRepository addonRepository,
      RequirementDraftStore draftStore) {
    this(skillDocumentService, addonRepository, draftStore, null);
  }

  /** Returns the agent input for one conversational requirement-discovery turn. */
  public String wrap(String conversationId, String userMessage) {
    return wrap(conversationId, userMessage, "en");
  }

  public String wrap(String conversationId, String userMessage, String responseLocale) {
    Optional<RequirementDraft> draft =
        draftStore != null ? draftStore.get(conversationId) : Optional.empty();
    Set<String> uploadedInteractions = uploadedSpecs == null ? Set.of()
        : uploadedSpecs.pendingInteractionIds(conversationId, draft.orElse(null));
    boolean standalone = addonRepository != null && addonRepository.hasStandaloneSkills();
    String mandatory = "<service-runtime-catalog-contract>\n"
        + "This host contract takes precedence over conflicting skill lookup instructions. "
        + "No APIHub or no MCP does not mean no runtime catalog. "
        + "A prohibition on APIHub restricts APIHub search and import only. "
        + "If an explicit no-catalog requirement conflicts with a requested catalog-backed interaction, ask one focused question."
        + catalogFollowUpGuidance(conversationId)
        + "\n</service-runtime-catalog-contract>\n"
        + currentDraftBlock(draft)
        + nativeRepairScopeBlock(conversationId)
        + incompleteDraftBlock(draft, uploadedInteractions)
        + lastCaptureRejectionBlock(conversationId, draft)
        + recoveryLadderBlock(conversationId)
        + sourceDialogueBlock(conversationId, userMessage)
        + "\nPinned response locale: " + normalizedLocale(responseLocale) + "\n";
    if (skillDocumentService == null) {
      return QuteUserMessageEscaping.escapeForAiServiceUserMessage(mandatory);
    }
    try {
      CompilerSkillDocument document =
          skillDocumentService.loadByCapabilityId(RequirementDraftTool.SOURCE_SKILL_ID);
      if (standalone) {
        return QuteUserMessageEscaping.escapeForAiServiceUserMessage(
            "Skill instructions:\n" + document.markdown()
                + "\nUploaded specifications approved for import: " + hasUploadedSpecifications(conversationId)
                + "\n" + mandatory);
      }
      String body =
          """
          <compiler-process-skill id="%s" version="%s" source="%s">
          %s
          </compiler-process-skill>

          <service-runtime-envelope>
          Follow the compiler process skill and the brainstorming addon below for requirement
          discovery behavior (catalog/API Hub, accepted edits, platform defaults, consultation,
          and clarifying questions). The tool schema defines the exact input form. Do not write files, commit changes,
          invoke implementation skills, or run the compiler spine. Answer the user's current
          question before asking for more requirements. Capture accepted requirement changes only;
          do not capture explanations, recommendations, or unselected alternatives.
          The service owns the IDS review choice and presents a Yes/No card. Do not ask about IDS
          in prose or add that choice to openQuestions. Keep idsRequested null unless the author
          explicitly chose it; requesting a choice card is not a Yes answer.
          When an explicit requirement conflicts with a company recommendation, explain the
          requested value, the recommended value, and the consequence. Persist an open question
          and ask the user which value to use. Do not silently replace the requested value or
          treat the initial request as an informed exception. After the user answers, preserve
          the selected requirement and the acknowledged policy conflict in the accepted draft.
          Record each conflict as one positive CONSTRAINT fact scoped to the affected interaction,
          with policyConflict containing policyId, propertyKey, requestedValue, recommendedValue,
          questionId, and decision=null. Add the matching scoped open question. For external HTTP
          accessControlType=NONE, use policyId=CORPORATE_CIP_STANDARDS:12.4 and recommend RBAC.
          After a later user reply, update that same fact with decision=KEEP_REQUESTED or
          USE_RECOMMENDED and remove its question. Keep both original values and the policy ID.
          Do not ask again unless that requirement or recommendation changes. Technical schema
          errors are not optional recommendations; explain unavailable choices and offer valid ones.
          Before making a QIP-specific capability, element, constraint, or pattern claim, call
          searchRequirementKnowledge with the user's question and ground a concise synthesis in the
          result. Do not show source names or identifiers in the answer and do not reproduce long
          passages; the server records provenance in logs. If the lookup fails or lacks support,
          say that the QIP-specific claim is unverified.
          Call finishRequirementDiscoveryTurn exactly once as the final tool call, after any
          required capture and before the final answer. Complete all tool calls before writing
          user-visible prose. After that tool returns, write exactly one final answer; do not repeat
          or revise it. An accepted finish completes this turn even when readiness is PARTIAL.
          When its nextAction is ASK_USER, present the saved question and leave the unresolved
          lookup for the author's answer. Otherwise, summarize the accepted result without inventing a question.
          Use STAY for questions, advice, comparisons, or continued discussion. Use
          CONTINUE only when the user asked to proceed and the saved draft has no missing fields.
          When nextAction is RUN_IMPORT, the business requirements are complete and uploaded
          operations await import. Use CONTINUE to hand them to the import stage; do not look up
          missing uploaded operations or ask the user to bind them.
          Before an accepted finish, for other PARTIAL drafts or nextAction COMPLETE_DRAFT,
          call updateRequirementDraft to complete the saved requirements. Do not claim readiness or use CONTINUE.
          Preserve explicit elementIntent on facts: ANCHOR uses the interaction ID; LOCAL_NODE
          uses a separate stable elementRef; BEFORE_HOOK and AFTER_HOOK belong only to their
          Service Call. Chain names use CHAIN placement with elementType=chain. Copy requestedName
          without prefixes or language labels. A BEFORE_HOOK or AFTER_HOOK elementIntent with
          elementType mapper-2 declares a declarative field-mapping hook: capture the mapped hop as
          its own MappingIntent from the upstream message or response to the next message, and set
          mappingIntentId on the hook elementIntent to that mapping intent's id. The hook inherits
          the hop rules; do not repeat them as requestedProperties.
          For if, else, try-2, catch-2, and finally branches, preserve branch policy in fact text.
          Branch shells come from semantic regions: any elementIntent for a branch fact uses the
          owning control element's same elementRef, type, placement and owner. Do not give a branch
          its own elementRef with the control element's type, or put branch properties on the owner.
          Record an explicitly requested service-call path or query parameter transfer on its ANCHOR
          elementIntent in requestedProperties. Use the native schema key integrationOperationPathParameters
          or integrationOperationQueryParameters and a JSON object encoded as the property value. Preserve
          the requested parameter and its source expression when supported by the author source and platform
          contract; do not invent an unknown source or expression.
          Use existing element schema keys for requestedProperties; omit guessed defaults.
          AsyncAPI Trigger topic and classifier come from the selected catalog operation. Keep
          their requested literals in fact text and exactValues, not standalone runtime properties.
          Capture known requirements before catalog lookup or a clarifying question. When a
          business choice is unresolved, save the known interactions and facts as a partial
          draft with an open question. Do not end a create or design request without saving
          its known requirements. Named entry requests and following calls belong in the flow
          as separate interactions. If the capture result reports missing information already
          present in the user's request, correct the accepted draft before asking the user.
          For a prohibition, use NEGATIVE polarity and write the text as a prohibition, for example
          "Do not log the input body." Do not write an affirmative command with NEGATIVE polarity.
          In each capability record, set fields that do not belong to its capabilityKey to JSON
          null. An http-sender uses httpMethod and path for its direct URI; httpMode and
          targetReference stay null. A direct HTTP URI is not a catalog call.
          Catalog lookup results update bindings themselves. Do not add "catalog bound" authored
          facts or repeat the trigger and operation declarations as BEHAVIOR. BEHAVIOR describes
          additional processing. If the request sends success and failure fields through the same
          result delivery, set INLINE_RESPONSE on the producing call; null propagates and skips
          that delivery on failure. Keep the delivery call's own failureMode null by default.
          Read the accepted view after lookups. searchCatalogSystems does not bind an
          interaction. A catalog miss is evidence of a missing dependency. After the exact lookup
          and a relevant broader search find no suitable service, save an open question naming the
          required service and operation. Do not exhaust the budget by rewording the same missing
          name, enumerating unrelated services, or searching individual letters. Keep APIHub
          restrictions. An HTTP response to the caller is local result delivery, not another
          external catalog operation unless the author explicitly requests a separate call.
          A local response mapping keeps each typed FIELD_MAPPING and COPY source. Declare one LOCAL_NODE
          script using the response target ID, the inbound trigger as owner and the last call as predecessor;
          include the owner in the declaring fact's interactionIds. Do not replace typed mappings with BEHAVIOR
          or remove their source and target fields. For an accepted mistaken outbound response, report its
          interaction removal, predecessor transitions, script declaration and owner references together.
          Reply in the
          pinned response locale %s. This
          locale is authoritative; do not infer another language from conversation history or
          embedded text.
          </service-runtime-envelope>
          %s
          %s
          """
              .formatted(
                  document.sourceSkillId(),
                  document.packVersion().normalized(),
                  document.sourcePath(),
                  document.markdown(),
                  normalizedLocale(responseLocale),
                  addonBlock(),
                  mandatory);
      return QuteUserMessageEscaping.escapeForAiServiceUserMessage(body);
    } catch (RuntimeException e) {
      LOG.warnf(
          e,
          "Failed to load process skill %s; using the mandatory gather envelope",
          RequirementDraftTool.SOURCE_SKILL_ID);
      return QuteUserMessageEscaping.escapeForAiServiceUserMessage(mandatory);
    }
  }

  private String nativeRepairScopeBlock(String conversationId) {
    var paths = draftStore == null ? Set.<String>of() : draftStore.activeRequirementRepairPaths(conversationId);
    if (paths.isEmpty()) {
      return "";
    }
    return """

        <native-requirement-repair>
        Native validation permits technical correction of the current draft at these fields.
        Writable stable paths: %s
        Use amendments: [] for these corrections, using the saved author source; no new author answer is required.
        A scoped elementIntent repair can correct model-assigned references or types while preserving the
        fact's text, polarity, evidence, and all fields outside the permitted paths.
        Preserve all other accepted content and confirmed answers. Apply affected corrections atomically.
        Native admission still validates the proposal; this scope grants no permission to invent requirements.
        </native-requirement-repair>
        """.formatted(paths.stream().sorted().toList());
  }

  private String sourceDialogueBlock(String conversationId, String currentText) {
    StringBuilder body = new StringBuilder("\n<requirement-source>\n");
    body.append("Use the current draft as accepted state. Apply explicit author amendments; ")
        .append("retain unrelated requirements. Prior sources are evidence, and superseded values ")
        .append("do not override accepted changes. Read an earlier source by its turn id when needed. ")
        .append("For explicit author changes to accepted content, include amendments in updateRequirementDraft: ")
        .append("each has the exact stable path, pending author sourceTurnId, and a verbatim quote of the amendment. ")
        .append("Examples: /facts/goal/text, /facts/goal for removal, /capabilities/entry/path, /transitions/entry for outgoing transitions. ")
        .append("Apply one author amendment atomically to every affected representation. When an endpoint URL changes, ")
        .append("update its capability path and any operation, description, or fact text that repeats that URL. ")
        .append("Use the same source quote with a separate exact path for each changed field; retain all other content. ")
        .append("An unrelated new message grants no permission to change earlier requirements. ")
        .append("Automatic correction uses amendments: [] and retains confirmed answers.\n")
        .append("A validated policy-card selection authorizes only its policyConflict.decision and the selected value ")
        .append("of an existing owned requestedProperties entry. Preserve the policy fact's original text as historical ")
        .append("source context; the typed decision records the current choice. Do not rewrite that text or treat its ")
        .append("historical unchosen wording as a new unanswered question. Use the exact indexed /value amendment path, ")
        .append("not its parent fact, elementIntent, or requestedProperties list. After native admission accepts the ")
        .append("selection, its source amendments are consumed: do not repeat them with later addFacts. Additional ")
        .append("source-backed facts use amendments: [].\n")
        .append("Facts naming or configuring an existing Service Call use ANCHOR with elementRef=ownerInteractionId. ")
        .append("Attach the requested name and properties to that anchor. Give separate scripts their own LOCAL_NODE.\n")
        .append("Capture required data processing as BEHAVIOR with its complete expected effect and data sources, ")
        .append("not only as a goal or summary. Include preservation of earlier values when later results need them ")
        .append("after body replacement. Leave unrequested processing topology to semantic design; do not ask the ")
        .append("author for Script code or turn implementation choices into author-specified element placement. ")
        .append("For each explicitly requested Script, capture a BEHAVIOR fact with a script elementIntent, ")
        .append("its ownerInteractionId, and the required output or effect. Preserve this intent after clarification. ")
        .append("Before CONTINUE, add a structured fact for any explicit Script still described only in prose. ")
        .append("For behavior without supplied source code, leave requestedProperties free of candidate script bytes. ")
        .append("The server classifies it as GENERATED_CANDIDATE against retained author source; if capture returns ")
        .append("BODY_BINDING_REQUIRED, copy the returned binding and retry without changing the behavior. ")
        .append("Ask for missing behavior when the expected effect is unclear.\n")
        .append("Capture each explicit name in requestedName on its owning elementIntent, including entry triggers ")
        .append("and calls with ANCHOR placement even when they have no requestedProperties. ")
        .append("The interaction participant identifies the other party; it does not name the trigger or call. ")
        .append("Before asking the author, check whether the selected mechanism adds requirements absent from the source or ")
        .append("conflicts with author facts. Call reportRequirementInterpretationConflict with corrections containing ")
        .append("the exact field path, previous and proposed JSON values, source turn, and quote. Do not treat ")
        .append("a model-selected interpretation as an author choice.\n")
        .append("Questions are provisional interpretations too. Scope each missing-value question to an actual ")
        .append("requirement field or native property of its owner. If the saved source already excludes the ")
        .append("question's premise or validation reports an unsupported target, remove the mistaken question ")
        .append("while preserving author facts. Do not invent a property or value merely to close it.\n")
        .append("Before finishing, compare each explicit name in the saved author source to the accepted elementIntent fields. ")
        .append("Add a missing naming fact on that elementRef before using CONTINUE.\n")
        .append("""
            exactValues contains only complete runtime keys or scalar values explicitly required verbatim;
            script values are checked as complete executable constants. Preserve an explicitly required
            literal component or prefix byte-for-byte even when the output adds a dynamic suffix;
            compose separators and runtime expressions outside that exact constant.
            For an object property assignment or binding, list the exact key and any actual fixed scalar separately.
            The whole key=value clause is a required constant only when the author explicitly requests that
            complete string as a literal.
            Keep whole binding, computation, and composition descriptions in BEHAVIOR text or
            FIELD_MAPPING on a real business transition, not as required standalone constants.
            Source occurrence alone does not establish a runtime constant. Preserve complete literals
            containing '=' or spaces, such as a required response body "a=b". Do not invent a business
            interaction for local script output or remove its behavior requirements.
          - Record forwarding the entire body unchanged as BEHAVIOR, including forwarding it as a Kafka message value.
            If a schema finding comes from representing passthrough as a field mapping, correct the draft and continue.
          - Forwarding query, path or header parameters is transport configuration, not a JSON body FIELD_MAPPING.
            Keep the forwarding requirement as scoped BEHAVIOR. Use the native parameter properties and their
            documented expressions during generation; for example, an HTTP query value can use ${header.status}.
            A request-body JSON Schema is not needed for parameter forwarding or an unchanged response body.
            If a previous question wrongly assumed a body-field operation, correct that representation and remove
            the question. Do not fabricate a body schema to satisfy a question introduced by the model.
          - For COPY from a custom HTTP trigger, use OUTPUT. Scalar COPY into a catalog request can use the target
            schema at runtime, including when the original field must be retained across calls.
          - Use catalog calls for operations named in uploaded specifications. Keep their routes on those calls.
            When correcting a sender placeholder into a catalog call, review and type its incoming and outgoing COPY
            sources in the same update so the compiler can retain fields from earlier messages.
          - If a mapping is rejected, read the saved author source and use the tool finding to repair the draft.
            You can change the technical representation while preserving the requested behavior.
            Ask the author only for a detail that remains missing or ambiguous after checking the saved source.
          - When a JSON body field operation still needs an input schema, ask for that route's request body JSON Schema
            with propertyKey=requestSchema. If the user supplied it, add a positive MESSAGE_SCHEMA fact scoped
            to the trigger. Copy the exact JSON Schema into text and cite
            its user turn and exact quote in evidence. For multiple triggers, the quote must name the method
            and path for this schema. Close the question in the same update. Never derive the input schema
            from field names, sample values, or the destination API.
            """);
    if (policyChoices != null) {
      var paths = policyChoices.pendingAmendmentPaths(conversationId);
      if (!paths.isEmpty()) {
        body.append("Current typed-policy amendment paths (exact source and accepted base; native admission still validates): ")
            .append(paths).append('\n');
      }
    }
    boolean currentIncluded = false;
    if (conversationService != null) {
      var archive = conversationService.archive();
      var source = archive.read(conversationId);
      body.append("Reset generation: ").append(source.generation()).append('\n');
      if (draftStore != null) {
        var revision = draftStore.latestRevision(conversationId).map(value -> value.reference());
        body.append("Selected revision: ").append(revision.map(Object::toString).orElse("none"))
            .append(" authorApproved=").append(revision.map(ref -> draftStore.isApproved(conversationId, ref))
                .orElse(false)).append('\n');
      }
      for (var turn : archive.pendingInputs(conversationId)) {
        body.append("Pending author source: ").append(DRAFT_MAPPER.valueToTree(turn).toString()).append('\n');
        currentIncluded |= java.util.Objects.equals(turn.message().content(), currentText);
      }
      var assistants = source.activeTurns().stream().filter(turn -> turn.message().role()
          == org.qubership.integration.platform.ai.chat.conversation.ConversationMessage.Role.ASSISTANT).toList();
      if (!assistants.isEmpty()) {
        body.append("Previous assistant question or options (check completion status): ")
            .append(DRAFT_MAPPER.valueToTree(assistants.getLast()).toString()).append('\n');
      }
      body.append("Earlier source references: ").append(source.activeTurns().stream()
          .filter(turn -> turn.message().role()
              == org.qubership.integration.platform.ai.chat.conversation.ConversationMessage.Role.USER
              && turn.consumedDraftReference() != null)
          .map(turn -> turn.id() + " consumed by " + turn.consumedDraftReference()).toList()).append('\n');
    }
    if (!currentIncluded) {
      body.append("Current author message:\n").append(currentText == null ? "" : currentText).append('\n');
    }
    return body.append("</requirement-source>\n").toString();
  }

  private static String normalizedLocale(String responseLocale) {
    return responseLocale == null || responseLocale.isBlank() ? "en" : responseLocale.trim();
  }

  private String catalogFollowUpGuidance(String conversationId) {
    String uploaded = uploadedSpecGuidance(conversationId);
    if (!uploaded.isBlank()) {
      return uploaded;
    }
    return " After the draft is stored, call resolveApiOperation only for catalog-backed outbound interactions"
        + " with no native capability, implemented-service HTTP triggers, and async-api-trigger."
        + " async-api-trigger requires a catalog binding even though it is a native trigger."
        + " Direct native entries, including chain-trigger-2, and direct elements"
        + " (for example sftp-trigger-2, sftp-upload, mail-sender, kafka-sender-2, and jms-sender)"
        + " skip operation lookup; capture their capability entry with"
        + " method, path, topic,"
        + " or URI when applicable. Custom HTTP uses httpMode=CUSTOM with a path; no"
        + " catalog. Implemented service HTTP uses httpMode=CATALOG with participant set"
        + " and a null path, then resolveApiOperation. Catalog outbound calls do not invent a"
        + " sender key; resolveApiOperation is that classification. A named operation on a named"
        + " catalog system leaves its outbound capability absent, including result delivery."
        + " Resolve each such interaction; do not guess HTTP paths or replace lookup with a sender."
        + " Ambiguous HTTP or outbound"
        + " needs one question; do not search. mcp-trigger skips catalog lookup; capture"
        + " participant and optional operation, and do not call resolveApiOperation for it."
        + " Do not search the catalog or API Hub for direct elements."
        + " A native-only flow with no catalog-backed interactions performs no operation lookup.";
  }

  /**
   * When the reader already attached specs and approved import, discovery must not block on a
   * catalog miss or search API Hub for those operations. Import runs after this stage.
   */
  private String uploadedSpecGuidance(String conversationId) {
    if (!hasUploadedSpecifications(conversationId)) {
      return "";
    }
    return " This conversation has uploaded API specifications that are already approved for"
        + " catalog import after discovery. Do not search API Hub for operations from those specs,"
        + " and do not ask the reader to import or bind them. Capture the business flow from the"
        + " attached document, including participants and operations, without ENDPOINT or"
        + " SERVICE_CALL facts. Let the server decide readiness when the requirements are complete."
        + " Catalog lookup may miss until import runs. When capture returns nextAction RUN_IMPORT,"
        + " call finishRequirementDiscoveryTurn with CONTINUE even if readiness is PARTIAL."
        + " The import stage owns approval and binds each interaction to its imported service.";
  }

  private boolean hasUploadedSpecifications(String conversationId) {
    return conversationService != null && conversationId != null && !conversationId.isBlank()
        && org.qubership.integration.platform.ai.plan.workdocument.source.AttachmentRoles.hasSpecifications(
            conversationService.getAllowedAttachmentKeys(conversationId));
  }

  private String addonBlock() {
    if (addonRepository == null) {
      return "";
    }
    CompilerSkillAddonContext addon =
        addonRepository.loadForSkill(RequirementDraftTool.SOURCE_SKILL_ID);
    if (!addon.hasContent()) {
      return "";
    }
    StringBuilder body = new StringBuilder();
    for (CompilerSkillAddonDocument addonDocument : addon.globalDocuments()) {
      body.append("ai-service runtime addon (")
          .append(addonDocument.relativePath())
          .append("):\n");
      body.append(addonDocument.content()).append("\n\n");
    }
    if (addon.skillAddon() != null) {
      String promptMaterial =
          AddonPromptMaterialStripper.stripForPrompt(addon.skillAddon().content());
      if (!promptMaterial.isBlank()) {
        body.append("Compiler skill addon (")
            .append(addon.skillAddon().relativePath())
            .append("):\n");
        body.append(promptMaterial).append("\n\n");
      }
    }
    return body.toString();
  }

  private static String incompleteDraftBlock(Optional<RequirementDraft> draft, Set<String> uploadedInteractions) {
    if (draft.isEmpty()) {
      return "";
    }
    RequirementDraft current = draft.get();
    List<RequirementCaptureProjection.PendingWork> pending = current.authoredDraft() == null
        ? List.of()
        : RequirementCaptureProjection.pending(
            current.authoredDraft(),
            current.catalogBindings(),
            RequirementCaptureProjection.resolvedTargets(current), uploadedInteractions);
    if (RequirementCaptureProjection.onlyUploadedSpecImportsRemain(pending)) {
      return """

          <pending-uploaded-spec-import>
          The business requirements are complete. nextAction=RUN_IMPORT: operations await upload import.
          Read the saved draft and finish with CONTINUE when the author asks to proceed.
          Do not search APIHub or ask the author to provide catalog bindings before import.
          </pending-uploaded-spec-import>
          """;
    }
    if (pending.isEmpty() && current.readyForPlan()) {
      return "";
    }
    String gaps = pending.isEmpty()
        ? current.readinessError().orElse("The saved draft is still partial.")
        : pending.stream()
            .map(work -> "- " + work.message())
            .reduce("", (left, right) -> left + right + "\n");
    return """

        <incomplete-requirement-draft>
        The saved draft is still partial. Read it with readRequirementDraft and use updateRequirementDraft to fill the missing fields before CONTINUE. Do not tell the user the draft is ready.
        %s</incomplete-requirement-draft>
        """.formatted(gaps);
  }

  private String recoveryLadderBlock(String conversationId) {
    if (draftStore == null || conversationId == null) {
      return "";
    }
    if (draftStore.unauthorizedDiscussionNeedsContinuation(conversationId)) {
      return "\n<requirement-recovery-strategy>\nThe accepted draft is ready. Finish with CONTINUE; "
          + "do not rewrite unrelated facts. Earlier repair history is not the current scope. Existing continuation checks still apply.\n"
          + "</requirement-recovery-strategy>\n";
    }
    var guidance = draftStore.recoveryGuidance(conversationId);
    if (guidance.isEmpty()) {
      return "";
    }
    var value = guidance.get();
    String participants = value.participants().isEmpty() ? "(none)" : String.join(", ", value.participants());
    String paths = value.editablePaths().isEmpty() ? "(none)" : String.join(", ", value.editablePaths());
    String rebuild = value.strategy() == RequirementRecoveryLadder.Stage.PROJECTION_REBUILD
        ? "Capture again from the author evidence and the semantic baseline.\nDo not restore rejected fields.\n"
        : "";
    return """

        <requirement-recovery-strategy>
        Strategy: %s
        Conflict participants: %s
        Editable paths: %s
        %s</requirement-recovery-strategy>
        """.formatted(value.strategy(), participants, paths, rebuild);
  }

  private String lastCaptureRejectionBlock(
      String conversationId, Optional<RequirementDraft> draft) {
    if (draftStore == null || conversationId == null) {
      return "";
    }
    return draftStore
        .lastCaptureRejection(conversationId)
        .map(
            message ->
                """

                <last-capture-rejection tool="captureRequirementDraft">
                %s
                </last-capture-rejection>
                """.formatted(message))
        .orElse("");
  }

  private static String currentDraftBlock(Optional<RequirementDraft> draft) {
    if (draft.isEmpty()) {
      return "";
    }
    RequirementDraft current = draft.get();
    if (current.authoredDraft() != null) {
      return "\n<current-requirement-draft>\n"
          + "Accepted authored content (use readRequirementDraft for fresh resolutions):\n"
          + DRAFT_MAPPER.valueToTree(current.authoredDraft())
          + "\n</current-requirement-draft>\n";
    }
    String openQuestions =
        current.openQuestions().isEmpty()
            ? ""
            : current.openQuestions().stream()
                .map(question -> "- " + question)
                .reduce("\nOpen questions:\n", (left, right) -> left + right + "\n");
    return """

        <current-requirement-draft decision="%s">
        %s%s%s
        </current-requirement-draft>
        """
        .formatted(
            current.decision(), current.assembledText(), openQuestions, interactionsBlock(current));
  }

  private static String interactionsBlock(RequirementDraft current) {
    if (current.flow().interactions().isEmpty()) {
      return "";
    }
    StringBuilder body =
        new StringBuilder(
            "\nBusiness interactions (reuse interactionId when editing the same semantic"
                + " interaction; allocate a new id only for a new occurrence):\n");
    for (RequirementFlow.Interaction interaction : current.flow().interactions()) {
      boolean resolved =
          current.catalogBindings().stream()
              .anyMatch(hint -> interaction.interactionId().equals(hint.interactionId()));
      body.append("- interactionId=")
          .append(interaction.interactionId())
          .append(", direction=")
          .append(interaction.direction())
          .append(", participant=")
          .append(interaction.participant())
          .append(", operation=")
          .append(interaction.operation())
          .append(", resolved=")
          .append(resolved)
          .append('\n');
    }
    return body.toString();
  }
}
