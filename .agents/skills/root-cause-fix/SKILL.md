---
name: root-cause-fix
description: Load when a skill you are following names root-cause-fix at its planning step, such as address-review, or when the user asks for it by name, before the first line of the fix. Fixes defects that someone reported and that are accepted as real (review findings, bug reports, failing regression cases); it does not search for the cause of a failure nobody has explained yet. Groups the defects into classes by root cause, states each class's rule, searches the other places that compute the same property, fixes at the layer that owns it (by construction first), builds a check that finds the members of a class with several, removes the cases earlier fixes added for the same faulty decision, shows each fix by a test or a run, and writes a record per class it fixes or defers that a reviewer can check.
---

# Fix a class of defects at its cause

The input is a set of defects that someone reported and an orchestrator accepted: review findings, bug reports, failing
cases. Each report names one input on which the code is wrong. The output is a record per class it fixes or defers, then
the fix and its evidence.

The orchestrator, the skill that loaded this one, gives the accepted defects, the place for the records, the earlier
fixes it knows of, and the reach: the code a fix may change without a further decision. For a change under review, the
reach is the files the change touches and the untouched callers of what it touches.

This skill never asks the user. It hands the orchestrator four decisions, each before the fix it affects:

- a defect it found and may not fix: a place outside the reach that gets a class's property wrong, or a defect that
  belongs to no class;
- a fix that needs what the repository does not have: a linter or its configuration, a dependency, a test framework, a
  build or CI step, or a source that tells apart two inputs the rule separates (section 6);
- a fix by construction that edits places that are right today, beside the smaller fix that leaves them (section 6);
- the deferral of a class's cause (section 6).

Loaded by name, with no skill around it, the agent is the orchestrator. The reach is the package or build module that
holds the reported places, the records go to a file whose path it gives the user, it asks the user about each of the
four, and it leaves committing and review to the user.

## 1. Classes

A class is the set of defects that come from one faulty decision, so that one change resolves them together: one edit
at the owner, or the same edit at each place that repeats the decision. A defect on its own is a class of one.
Where the input already groups the defects, start from its groups and check them: split a class whose members need
different fixes, and merge two classes with one cause. Two defects on one property that need different changes are two
classes, as a wrong unit conversion and an ignored override of the same timeout are.

## 2. The rule

For each class, write the rule the code breaks: one sentence about the property the code computes wrongly, from the
sources `test-authoring` §4 names and in a form a test could assert, not about the place it was reported. Not "line 212
leaves a quote unescaped in the header row" but "the CSV writer escapes every field it emits, whichever row and column
it is in". A rule that cannot be stated without a line number means the cause is not found yet.

A class is wording-only where its fix changes how something is said, and not what a program does, what a person or an
agent is told to do, or what a test or a check accepts: a typo, a stale comment, a local name or a test's name, the
wording of a message that no code matches. A corrected command in a runbook is not wording-only, and neither is an
assertion that now accepts another condition. A wording-only class needs its rule
("every comment that describes the changed method states the behavior after the fix"), the search of section 5 for the
other copies of the text, and the short record of section 11; sections 3, 4, and 6 to 10 do not apply to it. Every
other class changes behavior.

## 3. Axes

Load `test-authoring`, and list the axes of the rule, as its §4 defines them under *A bug fix is tested over the rule
the bug broke*. They are often the place the value lands in, the kind of input, the configuration, the call path, or the
size against a limit. The evidence of section 10 covers the axes: the cases that paragraph counts, in the form
`test-authoring` §7 gives them. Where that paragraph lets the explicit case alone be the test, say so in a line, with
its reason, and name each case the fix leaves untested, with its reason.

## 4. The boundary

Before accepting a fix, name a real input that a slightly wider version of it would get wrong, and keep it as a control
case that passes before and after the fix. The usual too-wide fix filters a whole category (a file type, a status code,
a log level, a kind of user) to remove one false report; its control is an input from the same category that must still
be reported. A fix that has no wider version, such as a corrected constant, has no control.

## 5. Cousins

Search the reach for the other places that compute the class's property: the other callers, the sibling overload, the
other kind of input in the same position, the twin build target, the other copy of the text. Start from the places the
reports already name, and search beyond them. A place that computes the property is a cousin even where it computes it
right today.

A cousin that is wrong today by the class's faulty decision belongs to the class and is fixed with it; one wrong for
another reason is a defect of its own, grouped by section 1. Outside the reach, look only as far as a search for the
same call or pattern goes, and edit nothing: a place it finds goes into the record, and to the orchestrator where it is
wrong today. Record what was searched and what was found.

## 6. The layer

Where one function is the only place that computes the property, that function owns it and the fix goes there.
Otherwise take the first layer the rule allows:

1. a type, schema, or contract in which the wrong state cannot be built;
2. one owner of the computation that every place goes through, such as one function, one table, or one constructor;
3. the shared helper every caller already uses.

A layer whose change would break a contract that code outside the reach relies on, such as a public signature or a
stored format, is not one the rule allows.

The first two are a fix by construction: afterwards no place outside the owner decides the property. For example, three
reports that each format a timestamp in the server's time zone at a different call site are one class, and its fix is
one owner of timestamp formatting. Where a fix by construction would edit places that are right today, the orchestrator
chooses: the record names that fix and the smaller one that leaves those places, with the shape of each (section 7).

Where the orchestrator defers the cause of a class, every member whose fix needs that cause is deferred with it, or the
decisions that depend on the cause are taken out of the change. A member fixed alone is the deferred defect with one
more input handled. A member whose fix does not need the cause, such as a wrong comment beside it, is handled on its
own. The deferral carries a follow-up that names the cause.

Where the rule gives two inputs different results and they look the same at the chosen layer, look for a layer, or a
source the code already has, that tells them apart. Where none is in the reach, hand the orchestrator the two inputs and
the decision the fix needs before writing it, and keep the rule as stated: restricting the rule to the inputs the code
can tell apart is the orchestrator's decision.

## 7. Fix shapes

Each fix has one of these shapes, which its record names (section 11):

- `removes_cause`: the property is now computed right where it is owned. Moving a decision to an owner that computes it
  right is this shape. So is completing the rule's own enumeration: an arm of a case analysis over a closed set, or an
  entry of the table that is the rule's content, such as the list of statuses a client retries.
- `adds_case`: the code now names one more input beside the computation, which is unchanged for the rest.
- `narrows`: the change no longer makes the decision. It carries a follow-up that names the change that will compute the
  property.
- `moves`: the decision moved to another place and computes what it computed before.

## 8. Earlier fixes

A property that was fixed before and is wrong again may show that the earlier fix handled its input and left the faulty
decision in place. The earlier fixes are the ones the orchestrator passes and, where the place that decides the property
already holds a branch, an exemption, or an entry for particular inputs, the commits that added those lines as fixes:
read their history.

The class is recurring where one change resolves its defect and makes an earlier fix's cases unnecessary, which is the
test of section 1 applied to the earlier defect. In a recurring class:

- The shape is `removes_cause` or `narrows`, never `adds_case` or `moves`.
- The fix replaces what the earlier fixes added for particular inputs: each such branch, exemption, or helper is
  removed, or becomes part of the general computation. The record lists each under Replaces with what became of it.
- A test that the earlier fixes added stays, with the expected result the class's rule gives (section 10). After a
  narrowing it states the known gap.

An earlier fix whose decision this defect does not come from stays as it is, and the class is not recurring.

## 9. A check that finds a class's members

A check is a program that finds the members of a class, so that the next member is caught before a review has to find
it. A class is considered for one when it has two or more members, the reported defects and the cousins the search found
wrong today, or when it is recurring. A member is one wrong decision at one place, with every input it gets wrong: two
reports of one decision are one member, and two wrong decisions in one function are two. Any other class goes to
section 10 as it is.

Such a class gets a check where a program can tell a member from a place that is not one, in code that outlives the fix,
for less than the members it could still find are worth. It gets none otherwise, as where the fix deletes the code the
members were in, the language already forbids the bypass, or a comparison would need a second implementation kept only
for it. The record gives the reason in a line. Otherwise take the first that applies:

1. **By construction.** Where section 6 chose a fix by construction, the check is what keeps code from going around the
   owner, such as a lint rule or an architecture test that rejects computing the owned value elsewhere. Its members are
   the places that compute that value outside the owner; a use of the same primitive for another value is not one, and
   serves as the check's control. Such a guard does not test the owner's result.
2. **Mechanically.** Otherwise, a check over the class's axes: a lint or static-analysis rule where the rule shows in
   the source (a call, a pattern, a missing argument); a property-based test that generates inputs along the axes; a
   metamorphic test, where a known change of the input relates the results in a known way; a differential or parity
   test, where two paths, an old and a new implementation, or the code and an executable specification must agree.
   Inputs added to a specification or a golden corpus count as a check only where they cover the axes beyond the
   reported points. `blackbox-test-design`, where installed, governs metamorphic relations and the comparison with a
   reference.

One check often finds several classes: a comparison of two paths that must agree finds every class in which they
disagree. Name the classes each check covers.

Build a check before the fix of any class it covers, and run it on the code as it is before that fix. It must fail on
every member within its reach and show each failure: a diagnostic per member for a source check, and, for a test that
stops at its first failure, each member's input as a case of its own. A member is out of a check's reach only where no
check of that kind can see it, as a call made through reflection is invisible to a source pattern; such a member is
named in the record and is shown by section 10 alone. A check that misses a member within its reach is corrected before
that member is fixed, and so is a check that an earlier fix left and that missed this class's defect. The members are
the places found, in the code and in the history section 8 reads: a form that none of them has does not make the check
wrong, and the record's Check says in a clause what the check matches.

Each other failure is decided by the class's rule. A place the rule does not make a member is the check's error: narrow
the check, or, where no narrowing excludes such places, drop it with the reason in the record. A member the cousin
search missed joins the class. Any other defect goes to the orchestrator.

A failure that this fix does not remove, because its class comes later or the orchestrator left it unfixed, becomes an
expected failure that the check still runs: one entry per diagnostic or per partition of the axes it flags, which fails
the check once the failure is gone. Each class's fix removes its entries. The check stays in the repository, run by a
command the repository's build or CI already runs, and is confirmed to run through it.

## 10. The fix and its evidence

For each class:

- Change the code at the layer the record names. If the fix turns out to belong elsewhere, update the record rather
  than patching around it.
- Check the fix on every cousin, not only on the reported input, and at the boundary: a fix that now applies the rule
  where it must not apply is a new defect.
- Show the defect and the repair where the difference can be observed, with what the repository already has. Where its
  tests can express the defect, each case section 3 owes has a test, and the test of each reported input and of each
  case whose outcome the fix changes fails before the fix and passes after it; an existing test or the check that
  already does so counts, and only what nothing covers gets a new test. Otherwise it is a run, a render, or a
  measurement whose command and results before and after go into the record: a benchmark for a slowdown, the rendered
  manifest for a values key, a repeated run for a flaky test. A defect in a test is shown by the test: the run that
  shows the defect as reported, the run after the fix, and a run in which it still fails on the defect it guards
  against. Where nothing the session can run shows the difference, as with the scopes of a CI token, the record says so
  and names what will show it.
- An expected result, new or changed, comes from the class's rule or from the project's reference for it, such as golden
  answers or an executable specification, never from the fix.
- Correct every comment and documentation page that describes the changed behavior, not only one that was reported.

A fix adds only the behavior a defect requires. An owner, a type, or a check that a fix by construction adds is not new
behavior. An improvement noticed on the way is not part of the fix.

## 11. The record

Before any code, write the record of each class that is to be fixed or deferred, in the place the orchestrator names.
Every class has:

- **Rule:** section 2.
- **Findings:** the ids of the defects it resolves.

A wording-only class adds **Places**: the reported ones, and what the search of section 5 covered and found. A class
whose cause is deferred adds the reason and the follow-up. Each of those is the whole record. A class that changes
behavior adds:

- **Change:** the concrete edit, and its shape (section 7); where the orchestrator has to choose (section 6), both
  fixes.
- **Layer:** section 6, and, where the layer comes from its list, why an earlier one does not apply.
- **Cousins:** what was searched and what was found, in the reach and outside it.
- **Axes** and **Tests:** section 3, the cases it owes and the test that covers each, or the run that shows it
  (section 10), and each case left untested with its reason.
- **Boundary:** section 4.
- **Check:** only where section 9 considers one: the check, the command that runs it, and the classes it covers, or the
  reason it gets none. The record of any other class has no Check line.
- **Replaces:** only in a recurring class: each case an earlier fix added, the fix that added it, and whether this fix
  removes it or makes it part of the general computation.

After the fix, the record of a class that changes behavior gains **Results** where a check or a run was its evidence or
the search found a cousin: the output before the fix and after it, and each cousin's disposition: fixed with the class,
outside the check's reach, or handed to the orchestrator.

```markdown
## C1: which responses the HTTP client retries

**Rule.** A request is retried when its method is idempotent and its response is a transient failure (429, 502, 503,
504); every other response is returned to the caller as it is.
**Findings.** F4: `GET` on `502` is returned to the caller.
**Change.** `retry.Retryable(method, status)` looks the status up in one table of transient statuses and the method in
the set of idempotent methods; `Transport.RoundTrip` and `webhook.Deliver` call it and lose their own status checks.
`removes_cause`.
**Layer.** One owner, `retry.Retryable`. A type does not apply: `http.Response.StatusCode` is an `int` that `net/http`
sets, so the package cannot narrow it.
**Cousins.** Searched the callers of `http.Client.Do` under `internal/`: `webhook.Deliver` (not reported) retries its
`PUT` on `503` alone.
**Axes.** Method: idempotent (`GET`, `HEAD`, `PUT`, `DELETE`) or not (`POST`, `PATCH`). Status: in the table (`429`,
`502`, `503`, `504`), another 5xx (`500`, `501`), or neither (`200`, `404`). The outcome depends on the two together.
Path: `Transport.RoundTrip` and `webhook.Deliver`, both through `retry.Retryable` after the fix.
**Tests.** `Transport.RoundTrip` on `GET` `502`, the input of F4, red on the base. `retry/retryable_test.go`: `GET` on
`503` and on `429`, the inputs of F1 and F2; `GET` on `500`, the boundary; `GET` on `404`; `POST` on `503`, the column
where the method alone stops the retry; `POST` on `500` and on `404`. `webhook.Deliver` on `429` through its own test.
**Boundary.** `500` and `501` are not retried: a fix that retried every 5xx would resend a request that failed for good.
**Check.** A test that walks `internal/` with `go/ast` and fails on a comparison of a `StatusCode` with a status in the
table outside `retry.Retryable`. Its control, `errors.Decode` reading the body of any status of 400 or more, stays
unflagged. Covers C1; runs in `go test ./...`.
**Replaces.** The `503` branch that the fix of F1 added to `Transport.RoundTrip`, and the `429` branch of F2's fix, each
`adds_case`: both removed, rows of the table now. Their tests stay: the table gives their inputs the same result.
**Results.** The check on the code before the fix flags the two branches in `Transport.RoundTrip` and the one in
`webhook.Deliver`, and passes on the fix. `webhook.Deliver`: fixed with the class.
```
