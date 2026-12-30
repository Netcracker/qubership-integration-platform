package localwork

import (
	"encoding/json"
	"fmt"
	"path/filepath"
	"strings"

	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/doccycle"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/doctriage"
	"github.com/Netcracker/qubership-integration-platform/tools/autonomous-fixer/internal/workcycle"
)

func documentationPrompt(inv workcycle.Invocation, evidence, base string) string {
	inv.Candidate.FileHashes = nil
	inv.Request.Context += "\nThe candidate.id is an opaque controller identifier. The controller verifies it. Use the supplied source revision and checkout.\n"
	guidance := inv.Request.Context
	inv.Request.Context = ""
	input, _ := json.MarshalIndent(inv, "", "  ")
	stages := map[workcycle.Stage]string{
		"docs-assess": "Investigate the whole supplied issue and its implementing merged changes against current help. Read relevant current source and every affected help page in full. Include changed consumers even when their help pages were not edited by the original PR. Treat the Jev classification, if supplied, as a hypothesis only. Keep source and docs unchanged. Return documentation with your decision, concrete summary, and claims linking source facts to existing help. Each claim needs an id, behavior, attribution, needs_change, source_evidence, documentation_evidence, and action. Compare the behavior before and after the implementing PR. Read whole help sections, configuration notes, and cross-references before declaring a gap. Separate a necessary correction from an optional explanation. Put independent preexisting documentation defects in separate_findings, with their own evidence and preexisting_independent attribution; they do not make this issue need a documentation patch. For no_change also prepare an English issue_comment with source/doc permalinks and the precise reason no help edit is needed. Uncertainty can be resolved by investigation; return investigate plus a specific question only when evidence or a real owner decision is missing. Do not force the case into its expected test branch.",
		"docs-write":  "Make the smallest correct change only under help/docs, using only the change-related claims that have needs_change=true. Preserve unrelated current documentation and record separate_findings without implementing them. Existing page edits are authorized. If a genuinely new page or section is necessary, return a question instead of silently changing the information structure. Reproduce reviewer findings and fix the confirmed ones. Return documentation with current claims/evidence and a Conventional Commits PR title plus a concise English PR body describing the reader problem, changed pages, and verification. Run focused checks as you edit; final checks are a separate controller stage. Leave changes uncommitted; do not create a real PR. If investigation shows no edit is needed, stop with a concrete question rather than inventing a patch.",
		"docs-review": "Review this documentation candidate independently against the issue, merged implementation, and current source. Verify factual correctness, reader scope, affected consumers, wording, links, and whether the patch is sufficient and minimal. Verify that it addresses the implementing change and does not repair separate preexisting findings. A renamed claim must not conceal a scope change. The assessment is evidence to challenge, not an authoritative verdict. Read actual files and diff against the base. Keep all files in the checkout unchanged. Return findings with id, location, scenario_id (the relevant documentation claim id), description and evidence. Return an empty findings list when no confirmed problem remains, together with fresh review evidence. Do not read the author's conversation or other review reports. The controller will return findings to the writer.",
		"docs-verify": "Verify the exact final documentation candidate after review. Run every required check from the controller request; report checks with exact id, outcome pass or fail, and new evidence. Inspect the changed text against actual source one more time. Check changed-page structure and local links/images. Use a scratch directory outside the checkout for generated indexes or temporary scripts. Do not change source or documentation. Product startup, screenshots and A/B data are not required for prose whose accuracy is established by source inspection; if a claim genuinely needs product measurement, report the specific missing verification. Return documentation with the final PR title/body and issue comment drafts and refreshed claim evidence. The drafts remain local.",
	}
	if inv.Stage == "docs-write" && inv.Documentation == nil {
		stages[inv.Stage] = "Investigate the whole issue and the alleged help gap, then make the smallest necessary help/docs change in this same session. The Jev recommendation is a hypothesis, not a requirement to produce a patch. Read the implementing before/after changes, current consumers, whole affected help sections, and cross-references. Return claims with fresh source/help evidence, attribution, and needs_change. Keep old independent defects in separate_findings. If current help is sufficient, return decision no_change, a valid reason, and an English issue_comment without changing any source or help file. If an edit is needed, return needed with missing_guidance or stale_guidance, the changed claims, and a Conventional Commits PR title/body. Edit only existing help pages. Return a structured question when genuinely blocked or a new page/section needs an owner decision. Run focused checks as you edit. The controller runs an independent review and final checks after a needed result."
	}
	sessionScope := "This controller owns the stage order and review sessions."
	claimGuidance := "When controller input contains documentation claims, preserve EVERY incoming claim ID, attribution, needs_change value, and collection (claims or separate_findings) in any returned documentation declaration. This includes already-covered behavior and unaffected consumers that need no edit. Keep their no-change action and refresh their evidence. Preserve separate_findings with fresh evidence, without adding their fixes to the patch. Add claims when necessary, but never silently drop an existing one. Protocol findings about a missing claim require correcting the declaration even when the text patch is already correct."
	routingGuidance := "The controller selects the entry stage. A direct docs-write entry combines the initial investigation and the edit; a docs-assess entry performs the investigation separately."
	fields := "documentation, findings, question, checks, evidence"
	findings := `Findings: [{"id":"...","location":"help/docs/path/readme.md:line","scenario_id":"claim-id","description":"reproducible problem","evidence":["absolute current evidence file"]}].
`
	authorExample := ""
	if inv.Stage == doccycle.AuthorStage {
		fields = "documentation, question, checks, evidence"
		findings = ""
		sessionScope = "Complete the investigation, any needed edit, and your own final checks in this session."
		claimGuidance = "Include source and help evidence for each changed behavior and any affected consumer whose guidance remains accurate. Record unrelated older documentation defects in separate_findings."
		routingGuidance = "The Jev route and recommendation are advisory inputs. Inspect the implementation and current help before deciding whether to make an edit."
		ids := make([]string, 0, len(inv.Request.RequiredChecks))
		for _, check := range inv.Request.RequiredChecks {
			ids = append(ids, check.ID)
		}
		stages[inv.Stage] = fmt.Sprintf(`Work on the issue in the supplied packet. A shared PR can contain other features. Start with the issue, file list, limitations, and relevant hunks. Search large attachments locally. Read each relevant diff hunk with its field names and surrounding lines. Resolve source and help paths from the checkout. Do not request interactive input or web searches.

Before editing, name the main user action or outcome in the issue and identify what the reader cannot do or predict with the current help. Trace the supported flow from the producer to the visible result. A UI component or action label alone does not establish that the current service uses it. Check the actual command, event, or API response, the consumer, and the relevant tests. Before promising which action the reader sees, follow the current code that chooses among actions. Check higher-priority branches and tests where the same status leads to a different action. Qualify the wording when an exception applies. If prior state can prevent an update, contrast that case with a successful update. Verify ordering before claiming a value is the latest or the first.

Inspect affected readers and cross-references. Check reference tables and examples that promise all fields. Trace each documented API route to its handler. Check version and bulk differences. Distinguish missing, null, and empty values when they produce different results. Keep direct API guidance when the issue changes a caller's inputs, interpretation, or recovery. Compare the same supported input before and after the change. Omit API differences that affect only how the service stores data when callers see the same result and need no new action.

When a setting changes, check both a fresh installation and an upgrade. Trace a previously supported configuration through the old and current readers. If an old file entry or environment variable stops working, tell upgrading users which setting to replace and how to keep the same behavior. Verify the old names in the previous version. Skip migration advice for internal changes that leave user input valid.

For changes to keys, defaults, or cleanup, follow one value saved before the fix and one saved afterward through the next read, import, or deletion. If old data stays under its old key or the operation skips it, explain any recovery the reader needs as part of the changed behavior. Verify that a supported workflow can produce the old state.

Compare the exact option, value, or threshold on the feature page and each related settings page. Read the matching table row or list item in full. Apply both descriptions to the same input. If one rules out a result the implementation allows, correct that passage even when another page is accurate. Cite the line that predicts the result. A heading or an introduction to the setting cannot establish coverage.

For restored_behavior and already_covered, account for each material outcome in the claims, including existing data when affected. Save the relevant help passages in documentation_evidence. If all instructions still work and the fix adds no reader action, leave the help unchanged. Avoid adding protocol details or recovery instructions for hypothetical uses. Self-explanatory controls can qualify for no_explanation_needed.

For a changed icon, trace the control through ui/src/icons/IconDefinitions.tsx. Check existing help/docs assets by icon key and component name. The hosted runner provides the locked Ant Design SVGs in ../node_modules/@ant-design/icons-svg/inline-svg/ relative to the checkout. For example, NodeIndexOutlined maps to outlined/node-index.svg. Compare viewBox and path data before reusing a copy. For a new standalone SVG, keep the original geometry and include the SVG namespace. Use the actual imported asset for custom icons. Distinguish an operation the reader must identify from a decorative icon beside a text label. If the task needs an image you cannot verify, report the missing source.

Edit only existing pages under help/docs. Prefer a short correction beside the affected step. If the guidance needs a new page, return a needs-human question with the proposed location before creating it. Ask before adding a section that needs an owner decision. Record unrelated defects you encounter separately. Do not search for more.

Check the final wording against the main scenario before running the checks. For source_facts, match each new instruction, limit, default, and example to a file and lines or an observed test. Inspect actual formatter output or a test for fallback behavior. Omit unverified optional details. For structure_links, check links and trace each named UI control to its visible label. Record the label and source location and use the exact label in Markdown bold.

Run all required checks on the final patch. The hosted runner provides marked and markdownlint. Run markdownlint --config .github/linters/.markdownlint.json followed by the changed Markdown paths. Use the installed tools without npx or npm install. Build the index with node ui/scripts/build-doc-index.mjs help/docs "$DOCS_SCRATCH/index". When docs-authoring requires fetch-docs, run (cd "$DOCS_SCRATCH" && node "$DOCS_FETCH") and inspect "$DOCS_SCRATCH/public/doc". Keep the supplied DOCS_SCRATCH path and use it for all temporary files. Write regular evidence files under DOCS_EVIDENCE, without links to the checkout. For each command, cite one nonempty report containing the command, exit code, and relevant output. If the command is silent, write "No output" in that report. Never cite an empty output file.

Fix concrete failures and repeat the checks affected by the fix. Rebuild the index after any help edit. Once the final text passes, return the result. Do not start another polishing pass or rerun checks for evidence formatting. Return a Conventional Commits PR title and body for a patch.
For a needed decision, include a top-level checks array with one passing result for each required ID: %s. Copy the IDs exactly. Give each result its own evidence references. You can include additional checks with unique IDs and evidence. If a check fails and you cannot fix it, return a verification-blocked question and include the failure evidence.
If current help is sufficient, leave the checkout unchanged. Return no_change under documentation.decision, include evidence in the claims, and write the English issue comment under documentation.issue_comment. Omit patch checks for that outcome.
Return a structured question when evidence, verification, or a decision about a new page or section is missing. Report evidence for the blocker.`, strings.Join(ids, ", "))
		authorExample = `
Return only the JSON object. Put decision, reason, claims, separate_findings, and publication drafts inside documentation. Put checks beside documentation. Omit top-level findings. If the issue and the shipped behavior differ, explain the difference in the relevant claim.
For already_covered and restored_behavior, fill every claim's action with the help path, line number or range, and a short verbatim quote from those lines. Copy the words from the checkout. A paraphrase or a line range alone is insufficient. Put your explanation in behavior and keep the quotes out of the issue comment.
Example of a complete no-change response:
{"documentation":{"decision":"no_change","reason":"already_covered","summary":"The help lists the supported archive formats.","claims":[{"id":"archive-formats","behavior":"The reader can choose ZIP for import.","attribution":"unchanged","needs_change":false,"source_evidence":["/absolute/evidence/import-source.md"],"documentation_evidence":["/absolute/evidence/import-help.md"],"action":"help/docs/import/readme.md:12 \"Import accepts ZIP archives.\""}],"issue_comment":"The import guide already lists ZIP as a supported archive format."}}
Put publication drafts inside documentation and replace the example paths with files from the current invocation. Top-level evidence is optional when the claims, checks, or question already cite the relevant evidence.
`
	}
	if inv.Stage == "docs-write" || inv.Stage == doccycle.AuthorStage {
		stages[inv.Stage] += " The publisher adds the issue reference. Omit issue-closing keywords."
	}
	return fmt.Sprintf(`You are executing one stage of a controller-owned QIP documentation task.
%s

The project guidance below is provided in full. The frozen issue and merged-change packet provide the GitHub evidence for this task. Read the named files and extract the evidence relevant to this issue. Apply docs-authoring and English wording conventions. Current committed source and help are the authority for shipped behavior; a historic diff or issue title alone is insufficient. %s Do not delegate or launch another model. Do not modify product code, run the product stack without a task-specific verification need, commit, push, comment, change labels/status, or create a pull request in GitHub. Save the result locally. Existing doctrine requiring a patch or product A/B for a code fix does not apply to a no-change documentation outcome. Do not ask a chat-only question and continue waiting: return the structured question below when blocked.

%s

Controller input:
%s

Source base commit: %s
Current stage: %s
%s

%s

Write fresh evidence under %s. Every returned evidence reference, including claim source_evidence and documentation_evidence, must name a nonempty file under this invocation's evidence directory. Record source/doc paths and line numbers or permalinks INSIDE those files. Earlier evidence under %s may inform investigation, but return fresh measurements and notes. All generated reports/scripts/check output belong outside the checkout.

Return exactly one JSON object, without a Markdown fence. Allowed fields: %s. The controller attaches candidate identity from its own snapshot; do not transcribe or calculate a candidate hash. Documentation shape:
{"decision":"needed|no_change|investigate","reason":"reason from the allowed pairs below","summary":"specific conclusion","claims":[{"id":"claim-id","behavior":"reader-visible behavior","attribution":"change_related|unchanged|unclear","needs_change":true,"source_evidence":["absolute current evidence file"],"documentation_evidence":["absolute current evidence file"],"action":"minimal change or precise no-change reason"}],"separate_findings":[{"id":"independent-finding-id","behavior":"unrelated older documentation error","attribution":"preexisting_independent","needs_change":true,"source_evidence":["absolute current evidence file"],"documentation_evidence":["absolute current evidence file"],"action":"record for separate triage"}],"pr_title":"...","pr_body":"...","issue_comment":"..."}.
%s
Allowed decision/reason pairs: needed uses missing_guidance or stale_guidance; no_change uses already_covered, restored_behavior, no_explanation_needed, internal_only, outside_help_scope, or preexisting_only; investigate uses insufficient_evidence or scope_unclear. For needed, set needs_change=true on at least one main claim. Every main claim with needs_change=true must have attribution=change_related for this decision. If the change makes an existing recovery step necessary, describe that step in the same claim as the changed behavior. Keep unrelated defects in separate_findings. A no_change decision has no main claim needing a change, even when separate_findings contains an older defect. Unclear main-claim attribution requires investigate. %s
%sChecks: [{"id":"exact configured check id","outcome":"pass|fail","evidence":["absolute current evidence file"]}].
Question when blocked: {"kind":"needs-human|verification-blocked","text":"specific question","needed":"answer, access, or owner decision needed","evidence":["absolute current evidence file"]}.
Omit unused optional fields. Never report an unavailable check as passed. A no-change decision is a valid successful documentation result and does not require a synthetic edit.
`, doctriage.HelpScope, sessionScope, guidance, input, base, inv.Stage, stages[inv.Stage], claimGuidance, evidence, filepath.Dir(evidence), fields, authorExample, routingGuidance, findings)
}
