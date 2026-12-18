---
name: test-authoring
description: >-
  Load before writing, editing, or reviewing a test in any language, and at the end of a coding task
  that changed behavior ("fix the bug"): the change owes tests, and this skill decides which. Also
  load when asked whether a change is tested enough, at which level a test belongs, why a test is
  flaky, whether a test could fail at all, how to name a case, how related cases share their
  setup, whether several cases may share one check, whether a new test takes its file's shape or
  reuses its helpers, which assertion to use and what it prints, how to fake a dependency, when a
  property-based or exhaustiveness test is owed, or how to read a mutation or coverage report. Its
  references cover JUnit 4, JUnit 5 and 6, AssertJ, Truth, Hamcrest, Mockito, jetCheck, ArchUnit,
  pytest, Go testing and testify, cargo test, Jest, Vitest, and node:test. Wording belongs to the
  developer-style skill of the repository's language, and the comment above a test to the
  doc-comment skill of its programming language; load those too.
---

# Authoring a test

This skill governs **what a test establishes, at which level, with which inputs, and how its failure reads**. Wording,
tone, and the phrasing of a name or a message once its content is decided belong to the developer-style skill of the
language the repository writes in: `english-developer-style` unless the repository's instructions name another, such
as `russian-developer-style` or `french-developer-style`; load it too. The comment or docstring above a test belongs
to the doc-comment skill of its programming language (`javadoc-authoring`, `godoc-authoring`, `pythondoc-authoring`,
`rustdoc-authoring`, `jsdoc-authoring`). The commit message and the pull request description belong to
`change-description-authoring`.

Where the expected value is unknown and has to be learned by querying another system (a legacy service being ported, a
vendor binary without source, a reference stand that answers a parity or golden suite), which questions to send it is
`blackbox-test-design`'s subject; load it too. This skill still governs each test that carries a question.

## 0. Which references to open

The rules below hold in every framework. What each framework prints, which of its assertions carry the values, where
the message goes, and how a case is named are in `references/`, one file per **role** a library plays in the test,
grouped by ecosystem. **Before writing the first assertion, read the file for the project's test engine and the file
for its assertion library** (a matcher library on JUnit adds the JUnit assertions file, as the rule on report forms
below says). Open the other roles' files where the change calls for them, and no other.

| Role | Decides | Files |
| --- | --- | --- |
| Test engine | The container and the name in the report (§7), parameterized case names, random order (§8) | `java/junit5.md` (JUnit 5 and 6), `java/junit4.md`, `python/pytest.md`, `go/testing.md`, `rust/libtest.md`, `javascript/jest.md`, `javascript/vitest.md`, `javascript/node-test.md` |
| Assertion library | Which call prints the operands, the operand order, where the message goes, grouped assertions, error assertions (§7) | `java/junit5-assertions.md`, `java/junit4-assert.md`, `java/assertj.md`, `java/truth.md`, `java/hamcrest.md`, `go/testify.md`. pytest, Go `testing`, cargo test, Jest, Vitest, and `node:test` are both engine and assertions, and their engine file covers this role |
| Test doubles | How the shapes of §5 and §6 look in the library, what a verification failure prints | `java/mockito.md` |
| Property-based testing | The seed, the reproducer, the explicit example a counterexample becomes (§4) | `java/jetcheck.md` |
| Structural tests | The test on an open set of classes (§4) | `java/archunit.md` |
| Mutation | What the tool's verdicts mean (§1, §10) | `mutation-tools.md`, one table covering every ecosystem |

Which files, in this order:

1. **The repository's instructions name the stack.** A line such as `Tests: JUnit 5 engine, JUnit 5 assertions; Mockito
   for doubles; jetCheck for property-based tests; ArchUnit for structural tests` selects the files, and nothing else is
   opened. Where the line is missing, step 2 finds the stack. A line, or a fact added to an existing one, is proposed
   only where the session had to establish a fact about a harness that neither a reference file here nor the existing
   line records, by a run or by reading its source: whether one call reports every mismatch and how it names each case
   (§7). Propose it in one sentence to the user of the session, apart from any text written for others: a pull request
   description, a review, and a message to another author carry no stack line, and a session with no user to ask
   proposes nothing. Write the line into the repository's instructions file (`AGENTS.md`, `CLAUDE.md`) only after the
   user agrees, and where the file is generated, as its header or the repository's build shows, into the source it is
   generated from; an edit to the output is lost at the next generation. Create no instructions file unasked. The line
   names the major version where the reference files split by it (`junit4.md`, `junit5.md`). Besides the libraries, it
   may carry a rule that decides how a new test is written, such as a library new tests do not use. For a harness that
   has no reference file here, the project's own or a library's, it also says whether one call of the harness reports
   every mismatch and how it names each case (§7). Maintainers may write their tests as if a harness reported every
   mismatch, or named each case by content, before it does, and accept a harder diagnosis until the harness does; the
   line then says so (§7). It carries no more: no rationale, and nothing about one test.
2. **Otherwise the imports of the nearest existing test of the same unit decide** (`org.junit.jupiter` against
   `org.junit.Test`, `org.assertj` against `org.junit.jupiter.api.Assertions`), then the build file. §9 already
   requires reading that test. In a repository with more than one test stack, the stack is the module's, not the
   repository's: the nearest test and the module's build file decide, and a stack line in the module's own
   instructions beats one at the root.
3. **The report rules of §7 come from the assertion library's file, never from the engine's.** `assertAll` is
   JUnit's grouping and `assertSoftly` AssertJ's; a project on AssertJ does not get the JUnit form because its engine
   is JUnit. A matcher library on JUnit (Hamcrest, Truth) borrows grouping and throw assertions from the JUnit
   assertions file, so such a project opens both.
4. **A reference is written for the latest minor of the major it names**, and marks no minor of its own. Where the
   project resolves an older minor and a call the reference names does not exist there, use the form that does. The
   compiler says so on the JVM, in Go, and in Rust; pytest, Jest, Vitest, and `node:test` say so at collection or on
   the first run; and the resolved version is one `grep` of the lock or build file away when a call looks new. A
   file covers one major, and where two majors differ in how a test is written they have two files (`junit4.md`,
   `junit5.md`).
5. **A role whose library has no file here** (Spock, Kotest, RSpec, PHPUnit, xUnit.net, GoogleTest, a doubles
   library other than Mockito, a property tool other than jetCheck) still follows the section that names the role.
   Take §7's report rules from the library itself: write one deliberately failing assertion in each form the change
   needs, read what it prints, and keep the form that prints the operands. Do not substitute the nearest file: a
   JUnit form inside an AssertJ test compiles and reports worse.

## 1. The correction that matters most

**A test exists to fail.** Its value is the production change it would catch, and a test that stays green under every
change of the code has established nothing, however many assertions it carries. The writer of the test is usually the
writer of the change, is rewarded when the suite is green, and can reach green by asserting less, by mocking the unit
under test, by computing the expected value with the code under test, or by restating the implementation. Every rule
below therefore says what a reviewer checks, because the letter of a rule can be satisfied by a test worth nothing.

**The test for a test is the change that breaks it, not the run that passes it.** Before writing the body, name the
production change that would make this test fail, and confirm that the change is a bug and not a decision. If the only
thing that would fail the test is a renamed field, a reordered call, or a changed constant, the test guards a decision
and will fire on the next redesign while sleeping through the next bug (§5, the change detector). If nothing you can
name would fail it, do not write it.

Two oracles turn that judgment into evidence, and a reviewer may ask for either:

- **Red on the base commit.** A regression test is observed failing on the code before the fix and passing after it.
  Check that the failure on the base commit names the bug's symptom, not a missing symbol. A test nobody has seen red
  is a claim. Whether the pull request description mentions the red run, and how, is `change-description-authoring`'s
  to decide; where a reviewer asks for the evidence, it is the test in its own commit ahead of the fix, or the failing
  output with its file and line.
- **A surviving mutant on a changed line.** Where the repository runs a mutation tool, read its verdict as the tool
  defines it: *no coverage* is a missing test; a mutant that does not compile is no information; *survived* on a line
  the change touched is a candidate gap, and the writer settles it. A survivor that changes behavior the
  specification defines is a missing or weak test, and the test is strengthened or added; a survivor that changes no
  observable behavior is equivalent, and is explained in the pull request, since no test is owed to tell two
  equivalent implementations apart; a survivor the writer cannot place is reported as unresolved, not as covered.
  Scope the run to the diff.

**A coverage figure is evidence of neither.** A line can be executed by a test that asserts nothing about it, so
`coverage is 92%` in a pull request answers no question about whether a test can fail. Do not offer it, and do not
demand it as the gate; ask for the red run or the mutation verdict.

## 2. The four readers

A test is read in four situations, and the same line is essential to one reader and noise to another. Every rule
below names the reader it exists for.

| Reader | Situation | Holds |
| --- | --- | --- |
| **T1 Red-build reader** | A test just failed, often in CI, often not their own | The runner's report: the container, the test name, the message, the values, the stack trace; frequently no IDE |
| **T2 Reviewer** | Deciding whether a change is adequately tested | The diff of the code and of the tests |
| **T3 Refactorer** | Changing the implementation with the behavior fixed | A green suite, and the expectation that it stays green |
| **T4 Next author** | Adding a case, a feature, or a fix beside existing tests, or reading them as the examples the documentation lacks | The test directory, and the question of where the new test goes and at which level |

The test, applied to every test and every line in it: **name the reader and what they learn from it.** T1 learns what
broke from the report alone; T2 learns which change the test would catch; T3 learns nothing, because a good test does
not mention them; T4 learns where the next case goes.

## 3. What a change owes in tests

**A change owes no test when it cannot change behavior.** A rename, a move, a formatting pass, a comment, and a
regenerated file whose output is unchanged owe nothing. A dependency bump, a regeneration whose output moved, and a
build or configuration change are the other case: they can change behavior, and an unchanged green suite is evidence
only over the surface that suite already covers. Name that surface, or test the behavior the bump was made for. A test
written for a change that cannot alter behavior asserts the decision rather than the behavior, which is §5's change
detector.

**Otherwise, choose the smallest level at which the changed behavior is observable through the unit's interface.**
Levels are defined by what a test may touch, not by how much code it covers: a small test runs in one process with no
network, database, file system, sleep, or system property; a medium test may use the local machine; a large test spans
machines. These three names are this skill's. Where the repository says unit, integration, and end to end, unit maps to
small, integration to medium or to a small test with a real in-process dependency, and end to end to large; choose by
the definitions above, and put the test where the repository puts tests of that level. A change owes its first test at
the smallest level that can observe it. It owes a second, larger test where that test establishes a failure mode the
smaller one cannot: the wiring between components, the behavior of a real dependency a fake cannot reproduce,
persistence, or a contract that crosses a process boundary (bytes on a socket, a schema, a message format, a value read
from the deployment environment). The process boundary is the usual case, not the definition. Where a larger test is
owed and the change adds none, the pull request names the existing test that exercises the path, or the reason there is
none. Elsewhere, it names the level only where the level differs from that of the unit's neighboring tests.

**A change made for speed or memory owes a test of the behavior it preserves and a measurement of the improvement.**
Assert that the result and the observable state are what they were, on the inputs the optimization special-cases and
on the one it does not. Measure the improvement where the repository measures: its benchmark job, its allocation or
operation-count check, a deterministic count the test can assert (calls to the backend, bytes copied, allocations
under a tracking allocator). Where none exists, the measurement is a before-and-after figure in the pull request with
the conditions it was taken under. A wall-clock bound in an ordinary functional test is §8's assertion range that
excludes valid outputs, and it fails on a loaded CI runner rather than on a regression.

**A deliberate behavior change updates the tests that encode the old behavior.** Find them before writing the new test:
they are the ones that fail on the change. Each is either updated, because the behavior it asserted is the behavior that
moved, or kept, because it caught a defect in the change. Every edited expectation is the behavior that moved, and the
reviewer checks each hunk of the tests against the change. The pull request names a test only where its hunk does not
show which behavior moved with it. A test edited until the suite is green, its new expectation matching no behavior the
change set out to move, is §5 arriving through the diff of the tests.

**A change to how the system reads or replaces what an earlier version left behind owes a test or a run that starts
from that state, not only from a fresh install.** The state is whatever the earlier version created and the new one
meets: a configuration file, keys or certificates, a persisted format or schema, a cache, a lock file, Kubernetes
objects that an older chart or `kubectl apply` created. Name what the earlier version leaves behind, where the test
gets a faithful copy of it, and the outcome the change promises: it keeps working, it migrates, or it fails with a
message that names the remedy. A faithful copy is a fixture recorded from the earlier version, or the earlier version
installed first and the change applied over it. A fixture that the new code writes and then reads back is not one,
because it tests the format the change agreed with itself. Where the project decides not to automate a one-time
transition, the change owes the documented remedy, verified by running it on the inherited state.

**A change that lets an existing setting reach a consumer it did not reach before owes a test or a run with the values
users already pass through it, not only with the documented example.** List the names the new consumer reads that the
old consumers also read, such as a values key both charts define, and cite the line that reads each. For each name,
give the new consumer a value meant for the old ones and assert what it does with it; the documented example settles
nothing when it means the same to every consumer. Where the value means something else there, the defect is in the
change, not in the test. A fix that keeps the value from the new consumer makes the test a silent case, and it owes the
control of §7: a value of the new consumer's own setting, where it has one, still reaches it.

**A change that replaces a mechanism owes a run of its failures, not only of its success.** A mechanism here is what
waits for a state or retries until it holds, and reports when it cannot reach it: a wait loop, a build target or a
deployment step that polls, a client that retries. Two faults are owed: the one the old mechanism met most often, which
its error handling or the CI history shows, and, where the new one waits in a loop, the fault on which one attempt waits
longest. On the second fault, count each attempt at its call's own timeout, the default where nothing sets one, and a
call with no timeout as never returning. Count a deadline checked before each attempt as overrun by up to one attempt
and one sleep. For each fault, name from the old code how long the old mechanism took to fail and what it printed, run
the new one on the same fault, and state both durations and both outputs in the pull request. Where the new one fails
later than the old, it gets a deadline that bounds the whole wait, last attempt included, at the old one's time to fail;
where it prints less, it prints what the old one printed; either may instead give its reason in the pull request.

The rows below are examples, not a list to match a change against. Write the row a change needs from the rule: name
what the changed behavior is observable through, then ask what a larger test would establish that the small one
cannot.

| Change | First test | Second test | What the reviewer checks |
| --- | --- | --- | --- |
| A bug fix in a private helper | Small, through the caller that reaches the helper, over the rule the bug broke (§4) | None, unless a larger test would establish wiring, a real dependency, or persistence the small test cannot | The cases cover the rule the bug broke as §4 asks; the test reaches the helper through its caller, not by reflection or widened visibility; the explicit case that shows the reported symptom was seen red on the base commit (§1) |
| A new method on a unit's interface | Small, one case per partition and boundary of its inputs (§4), through the method itself | Medium only where the outcome depends on a real dependency a fake cannot reproduce | The partition list against the specification; no mock of a collaborator where a fake exists |
| A change to an error or failure path | Small, one case per partition of the rule the change moved (§4): the rule that decides whether the operation fails, or the one that decides what a failure leaves behind. Each case asserts its specified outcome; a case where the operation fails asserts the type or the sentinel and the state left behind | None, unless the error crosses a boundary in a form a peer reads | The assertion is on error semantics, not on the message string (§7); the state after the failure is asserted, not only the throw |
| A change to what crosses a process boundary: bytes on a wire, a schema, a message format, a serialized value | Small, feeding recorded or hand-built bytes or records to the reader with no socket or file | Medium, against the real peer or its wire-level fake, because the contract crossed a process boundary | The expected bytes are literals or captures, not produced by the writer under test; the medium test exists or is named |
| A change in a configuration default | Small, asserting the behavior the code shows when nothing is set, through the accessor the rest of the code reads | Medium or large, where the default is read at deployment and the change altered the deployment path | The test asserts the behavior that depends on the default, not that the constant equals itself |
| A change to how state an earlier version created is read or replaced: a file, a key, a schema, a cache, deployed objects | Where code reads the state: small, feeding the reader a copy recorded from the earlier version | Medium or large, installing the earlier version first and the change over it, where the replacement happens at deployment | The copy comes from the earlier version, not from the code under test; the promised outcome is asserted: keeps working, migrates, or fails naming the remedy |
| A change that lets an existing setting reach another consumer: a pass-through variable, a flag, an environment variable, a property, a values key | Small where the new consumer is code the test calls in one process, such as a parser or a client, with a value users pass for the old ones; medium where it is a tool that reads files, such as a chart under `helm template` with a key both charts read | Medium or large, running the new consumer with that value, where its effect shows only when it runs or is deployed | The names both consumers read are listed; the value comes from what the old consumers read, not only from the documented example; what it does to the new consumer is asserted |

Three questions tell a chosen level from a defaulted one: where the level differs from the neighboring tests', or a
larger test is owed and not added, does the pull request say why; does the small test mock the very boundary the change
altered, which establishes nothing about that boundary; does an existing larger test already cover the path. `Covered by
the integration tests` with no test name is a claim, not an answer.

## 4. Which inputs

Inputs come from the signature and the specification, never from the branches of the implementation: a partition read
off an `if` in the code tests that the code does what the code does. **Partition the input whose handling the change
touched, and for a bug fix the rule the bug broke, not every input the signature has.** The other arguments keep the
value the existing tests already use, unless one of them can influence the changed behavior (another encoding, another
mode, a prior state), and then it is varied too: one case per partition of it that the changed behavior distinguishes,
and the reviewer checks that each such case would fail with the changed behavior wrong for that value alone. The
decision table and the transition list below are scoped the same way, to the conditions and the states the change
reached.

This section counts cases, and §7 decides their form. A case is usually a test of its own. §7 says when cases are the
rows of one table, and when a case stands beside its controls in one act. The counts of this section hold in every
form.

**A bug fix is tested over the rule the bug broke, not on the reported input alone.** State the rule as the
documentation or a specification gave it before the change, or as the task statement gives it, in one sentence a test
could assert. A result none of them allows on an input they accept, such as a crash, breaks a rule too; a change that
adds a guarantee none of them gave fixes no bug. "A CSV field is quoted when it contains the delimiter, a quote, or a
line break" is a rule; "the value `a,b` in the third column is written unquoted" is one input. The axes are the inputs
the rule's outcome depends on and the paths it has to hold on. One is the input the rule reads: each character that
forces quoting. Another is an input that changes the outcome, such as the delimiter setting: `a;b` is quoted with `;` as
the delimiter and not with `,`. A third is another path the specification requires to apply the same rule, such as the
header row or the streaming writer. An axis is a choice the test makes; an interleaving that only the scheduler picks is
not one. The stopping rule at the end of this section counts the cases the axes owe, and a combination of axes is owed
only where the decision-table bullet asks for one. Run a case on each other path the rule covers, and on another input
of the same path that may show the reported symptom, on the base commit and after the fix. A case whose result after the
fix breaks the rule in a way the base commit did not is a defect the change caused, and the change fixes it. One that
shows the reported symptom on both is a second instance of the bug: where the change does not fix it too and the task
does not ask it to, leave it out and name its path and input as an open defect, in a place the end of this section
lists. One case is an input that shows the reported symptom on the base commit, kept as an explicit example. It is the
reported input, reduced where it is large or cannot enter the repository, or one built to show the symptom where none
reproduces it. Where no hook, latch, or injected scheduler the code offers can order a race, the explicit case repeats
the racing operations: it fails in a recorded share of runs on the base commit and in none of as many runs on the fix.
The other cases may pass on the base commit; each still names the production change that would fail it (§1). The
explicit case alone is the test where no axis of the rule has a second partition or a boundary, or where no oracle gives
the outcome of any other input: no expected value can be derived for it, and no relation or reference answers it.

- **One case per equivalence partition.** Partition each input into classes the specification treats alike, valid and
  invalid; the classes do not overlap and none is empty. One value stands for its whole class. A second value from
  the same class earns its place only where it is a boundary, a distinct representation (another encoding, a
  different collection shape, a Unicode form), an interaction with another input, or a known regression; otherwise
  it is a redundant case, not a stronger suite. Test each invalid class alone, because two invalid inputs in one call
  mask each other: the first one rejected hides whether the second would have been. Two inputs that one act evaluates
  separately, such as two lines of one linted source, are not one call; §7 says when they share an act.
- **Each boundary and its neighbors.** For an ordered input, test the minimum, the maximum, and the value just outside
  each (two-value analysis); add the value just inside where a wrong operator is plausible, since `x <= 10` written as
  `x == 10` passes 10 and 11 and fails only on 9.
- **A limit set elsewhere on the same work.** Where the change sets or moves a limit and another layer bounds the same
  work (the caller or the wrapper, what the code starts, the environment), two cases are owed: the changed limit set
  just past the other, asserting which one fires and what the user sees, and the defaults, asserting that the inner
  limit fires first. A limit on one operation inside the work, or on work that only overlaps it, is not such a layer.
  For a duration, control the clock (§8) or assert the relation between the configured values where the code reads them,
  rather than waiting the duration out. Where the first case cannot pass because the other limit is fixed outside the
  documented configuration, the defect is in the code, not in the test.
- **A decision table when the outcome depends on a combination of conditions.** One case per feasible column, so the
  happy column is not the only one tested.
- **A state-transition test when the behavior depends on history.** Every valid transition once; each invalid transition
  as a case of its own.
- **The state the system starts from, where the change reads or replaces what an earlier version left behind.** A
  fresh install and the inherited state are two partitions of that input, and a suite whose every run starts clean
  tests one of them. §3 says what the inherited-state case carries.
- **A property-based test for an invariant over a large domain**, where enumeration would list examples forever. It
  costs the T1 reader a reproducer. A failure carries what replays it: the seed or the reproduce blob the framework
  prints, or a seed the test pins where the framework prints none. Each shrunk counterexample the tool ever found
  is added as an explicit example, so that the failure can be rerun by name. Ordinary runs explore fresh inputs; a
  pinned seed is for replaying a failure, not for every run.
- **A relation between two results where no expected value can be stated for each input.** A metamorphic relation
  transforms the input in a way the specification says changes the output in a known way or not at all, such as
  reordering the rows or adding a column no rule reads; `blackbox-test-design` §4 lists the relations over the shape of
  an input. A comparison of two paths runs one input through two paths the specification requires to agree: a batch call
  over two records and the two single calls it replaces, a streaming decoder and the buffered one, a fast path and the
  general path it short-cuts. The relation is the oracle, so a defect escapes it where the wrong results still satisfy
  the relation. Where the specification gives the value for some input, a case with that value as a literal stands
  beside the relation. The reviewer checks the transformation and the mapping from one output to the other against the
  specification. The evidence that a violation of the relation fails the test is one of two: the relation was seen red
  on the base commit (§1), or the code under test has a step where a defect would break the relation, such as a step
  that only one path takes, or one whose input the transformation changes.
- **A test on an open set when the change adds a member to one**: a constant to an enum, an implementation to an
  interface, an entry to a registry, a type to a mapping. The test enumerates the set from the code (`values()`, a
  class-path scan) and asserts the property every member has to satisfy, or compares the set with the second place that
  enumerates it, so it fails on the next author who adds a member and handles it nowhere. Reading the set from the code
  is right here: the set is the input, and the property is still stated by hand, as §5's row *Expected value computed by
  the code under test* asks of the expected value. Where the compiler checks exhaustiveness (`match` on a Rust enum,
  `switch` on a sealed type, a `never` check in TypeScript), rely on it and write no test. Where ordinary changes add
  members, such as test files, migrations, or route handlers, a count or a list of them written into the test by hand
  does not replace the enumeration, for the reasons and with the exceptions §9 gives.

The partition set against the specification is a judgment no tool checks. Make it from the specification and the
existing tests, and stop when every partition of the changed input has one case, every boundary of it has a case, every
partition of a varied argument that the changed behavior distinguishes has one, and every feasible column and transition
the change reached has one, counting the tests that already exist, and a run the change records where the repository's
existing test harness cannot express the case. For a bug fix, each axis of the rule the bug broke counts as a changed
input, except where the bug-fix paragraph of this section lets the explicit case alone be the test or names a case as an
open defect. Name a partition in the commit message, the pull request description, or the ledger or fix record a review
of the change is handed, only where the change leaves it untested, with the reason, or where the specification leaves
its expected behavior open; ask about the second where the session has a user to ask.

## 5. A test that cannot fail

These are the shapes a writer optimizing for green produces, and each is visible in the diff. The T2 reader looks for
them first; a mutation run confirms most of them.

| Shape | How it shows in the diff | Repair |
| --- | --- | --- |
| No assertion, or a print of the result in its place | No `assert`, `expect`, or `verify` after the act; a `print` or `console.log` of the value | Assert the value the behavior defines |
| Expected value computed by the code under test, or by a helper that repeats its arithmetic | The expected operand calls production code; a loop builds both sides | A literal or a hand-derived fixture, checked against the specification, not pasted from the code's output. A relation of §4's relation bullet is not this shape |
| Assertion on a value the test itself supplied | The operand is a test-local object also used in setup, with no call on the unit between | Read the value back through the unit's interface |
| The unit under test, or the collaborator the test names, replaced by a mock | The mock target is the symbol the test name or the diff changed; a spy on the unit; a partial mock | Remove the double, or move it below the side effect the test depends on |
| An assertion on the mock | The operand is a configured return value; a `was called` check is the only assertion | Assert the unit's output; delete the assertion on the double. Where the call is the behavior (a notification sent, a row written), verify the recipient and the payload, as §6 allows |
| Passes only because nothing threw | A bare call; `assertDoesNotThrow` alone; `try { … } catch { fail() }` with no assertion after | Assert the returned value or the resulting state. Where completing without an exception is the contract (a second `close()` that used to throw), the test is a regression test: its name says what no longer throws, and the red run on the base commit is its evidence |
| A change detector | An in-order verification chain that mirrors the method body; a constant compared with its own literal; a snapshot of private structure | Test the behavior that depends on the decision: `retried five times and made no sixth attempt`, not `MAX_RETRIES == 5` |
| An assertion weakened until it passes | Equality replaced by not-null, a type check, `contains`, `length > 0`; a widened range or delta | Assert the value. An existence check where the behavior defines a value is a sanity check, not a test |
| A snapshot accepted unread | The snapshot file updated in the same commit as the behavior, with no note on what changed | Read it, name what changed and why, and narrow it to the output the behavior defines |
| A regression test never seen red | No failing run on the base commit, by the author or by a test-first commit | The red run on the base commit (§1) |
| An assertion that is never executed | The assert is not on the test's straight-line path: behind a condition that is false, in a loop over an empty collection, after an early return, inside a callback nothing invokes, or after a line in the same `try` block that throws first, with a `catch` that swallows it | Move the assertion to the top level of the test, or assert the condition that was supposed to hold before it (the collection is not empty, the callback ran); delete the swallowing `catch`, or assert on the exception |
| A check over every member of a set the test selects by a glob, a path, or a package name, which also passes when the selection misses a member | A rule, a parser, or an assertion run over the files or classes a pattern selects, with no errors as its only expectation, or with the selection tied to the tree by a count written into the test | Compare the selection, as a set, with the same set enumerated another way (a directory walk, the version-control index, the registry the code reads), and report the members missing from either side. The second enumeration does not reuse the first one's pattern or matching code; if it does, both miss the same members, which is the row *Expected value computed by the code under test* applied to the selection. A selection that is the set's own definition, as `values()` or the registry itself, and an unfiltered scan of a directory owe only the check that the selection is not empty |

Each repair can be gamed in turn, and the reviewer checks the second step too: an assertion added to satisfy the row
*No assertion, or a print of the result in its place* can be a sanity check (*An assertion weakened until it passes*);
a literal added to satisfy *Expected value computed by the code under test* can be the pasted output of the code
under test, so the reviewer derives the value from the specification or by hand; a mock moved one level down can
still swallow the side effect the test depends on, so the reviewer lists the side effects the double drops.

## 6. Keeping the test green across a refactoring

The T3 reader changes the implementation with the behavior fixed and expects no test to go red. A test that fails on a
pure refactoring found nothing and cost them a fix; a refactoring pull request that edits tests is the moment the
change detectors of §5 show themselves, so flag every test it touches and examine it.

- **Test through the unit's interface, at the boundary the project draws.** That boundary is the stable behavioral
  interface the rest of the code uses, public or package-internal; it is not language-level visibility. A private
  helper is tested through the caller that reaches it; a focused internal test is right where the caller's setup is
  disproportionate or hides the failure, as long as the name is already an interface for a production reason:
  production code in another file or module calls it, the module exports it, or the neighboring tests of sibling
  units bind at the same level. A name only the test would reach is not one, whatever it is called. Never widen
  production visibility, and never add an export for a test. A test bound to an incidental name, by reflection, a
  test-only export, a widened visibility annotation, or a `_private` call, breaks on every rename.
- **Verify state, not interactions.** Assert the return value or the observable state. Verify a call only where the
  call is the behavior: a state-changing call to a collaborator outside the unit, such as a message sent or a row
  written. Verifying that a query was made is redundant and brittle, because the code can call the right method and do
  the wrong thing with the result. Absence, count, and order are verified where the contract defines them: rejected
  input causes no outbound call; a cache hit is established by the backend seeing one call, not by the second read
  returning the right value; the notification is sent after the commit, not before. `verifyNoMoreInteractions` over
  every collaborator and an `InOrder` over an incidental sequence pin the mechanism instead, and fail on the next
  refactoring.
- **Prefer the real dependency; then a fake; then a stub; and interaction verification only where the interaction
  is the contract**: an outbound command to an unmanaged out-of-process dependency, or a call the behavior
  promises to avoid. Leave the real thing only where it is slow, non-deterministic, or cannot be constructed
  in the test. A fake is a working implementation with a shortcut (an in-memory store); a stub returns canned values. A
  mock of an in-process collaborator tests a fiction. `Unavoidable` is a claim: the reviewer asks which of the three
  reasons applies, and which side effects the double drops.
- **Do not mock types you do not own.** A mock of a library class encodes today's assumption about the library, and
  the test keeps passing after the library changes its answer. Wrap the type and fake the wrapper, or use the real
  implementation.
- **Assert the fields the behavior defines.** Compare a whole value only where the whole value is the behavior, such as
  a pure function's result, and keep at most one whole-equality test per common case. Whole-object equality on an
  entity fails the day an unrelated field is added.
- **No logic on the path to an assertion that a reviewer cannot check against the specification.** No condition decides
  whether an assertion runs, and no loop or concatenation computes the expected value: a test with such logic can be
  wrong in the same way as the code, as an expected URL built by concatenation hides the double slash the literal would
  show. What stays is code a reviewer checks at a glance or against the specification: the comparison (`if got != want {
  t.Errorf(…) }`), a loop that feeds a table of literal cases to `t.Run` or to a parameterized runner, and the
  transformation and the mapping of a relation of §4.
- **Test the contract your code makes at its boundary, not the framework's mechanics.** That a router invoked a
  registered handler is the framework's test. A constructor, a getter, or a forwarding method earns a test only where
  it validates, defaults, derives, or causes a side effect.
- **Production code carries no test-only method.** A `reset()` that only tests call is test logic in production and a
  hook for shared state (§8). Cleanup lives in test utilities.

## 7. The failure report

A failing test is read as a bug report by someone holding only the runner's output. Four things write that report,
and each fact belongs in exactly one of them; the comment above the test is not part of it. Decide what each carries
before writing the next.

| Part | Carries | Not |
| --- | --- | --- |
| **The container** (class, module path, `describe` block, parent test) | The unit under test and the condition every test in it shares | A file name; a fact true of one test |
| **The test name** (method, subtest, `it` string, parameterized case id) | The scenario and the expected outcome, so the failure line reads as a sentence: `a negative count is refused`. A test that holds a case with its controls states the rule they establish, and the case's partition where the rule has several tests: `a type variable is rejected only when its declared bound admits null` | A location (`testEnsureBytes`), an ordinal (`case 3`), an issue number, `and` or `but` joining the outcomes of two inputs or two scenarios (`rejects a negative count and accepts zero`) |
| **The assertion** | The values: got and want, printed by an assertion built to print them, in the operand order the framework labels | A boolean wrapped around a comparison, which prints `true` and `false` or the expression text |
| **The comment above the test**, read only by someone who opened the file | Usually nothing. Otherwise one or two sentences on why a test that looks as if it cannot fail exists, or where a part of the expected value comes from when the arguments do not show it | The name or the rows retold, headings between the rows of a table included; the role of an input (`the case`, `a control`); what the code did before the change; why the expected value is that value, which the message carries |
| **The message** | The function and the input where the assertion cannot print them: `ensureBytes(-2147483648)`. Where the expected value would look wrong to a reader who knows the specification, also why it is that value, naming the specification it departs from or the release that returns it too, not the mechanism that produces it: `size() after clear(); 2.4 returns the size before clear as well, where Collection asks for 0` | The scenario the name states; the values the assertion prints; `failed` |

The name, the values, and the message are printed in the report; the comment above the test is read only by someone
who opened the file. So a fact the red-build reader needs goes in one of the four parts, never in the comment alone, and
the message may not repeat the name.

**Most tests need no comment.** Write one only for a question that someone who opened the file would still ask after
reading the name, the rows, and the assertions: why a test that looks as if it cannot fail exists, or where a part of
the expected value comes from when the arguments do not show it. One or two sentences. The comment does not:

- restate the name or the rule the rows already show. A comment the reader could rebuild from the method name and the
  case names carries nothing, and §3 of the doc-comment skill of the language (`javadoc-authoring` for Java) says the
  same of any doc comment. A heading comment between the rows of a table or a method source (`// requests that are
  retried`) restates the rows below it: name each row instead;
- use this skill's working words. *Case*, *control*, *partition*, *act*, and *base commit* help the writer and the
  reviewer choose the form of a test, and mean nothing to its reader. No comment, test name, case name, or message
  labels an input as the case or a control: name what the input is (`an empty list`, `a trailing comment`), not its role;
- narrate the change. That an input passed before the fix, that a guard was already right, or what the code used to
  do belongs to the commit message. The comment on a regression test may carry one past-tense sentence of the defect,
  where §1 of the doc-comment skill allows it;
- explain why an expected value is what it is. That reason goes in the message (the table above), where the reader of
  a failed build sees it before deciding which side to fix. Where a part of the expected value comes from the test's
  own arguments or setup, such as a suffix an argument adds, is construction and may stay in the comment; why the
  unit returns that value is the message's.

- **Use the assertion that prints the operands.** `assertEquals(expected, actual)` prints both; `assertTrue(expected
  == actual)` prints `expected: <true> but was: <false>`, with or without a message, and leaves the reader to
  reverse-engineer the values from a stack trace. The same holds for `assert!(a == b)`, `assert.ok(a === b)`, and a
  boolean computed one line before a bare `assert ok`. A boolean assertion on a method that returns a boolean is
  right: it prints what there is to print.
- **Keep the framework's operand order**, so the labels are right: got before want in Go; expected before actual in
  JUnit and testify; the actual value first in Hamcrest (`assertThat(actual, is(expected))`), AssertJ, Truth, Jest,
  Vitest, and `node:assert`. A swapped pair prints the bug as the expectation. The references carry the order per
  framework.
- **A parameterized case carries a name that identifies it.** An index alone is a location, and two cases with one
  name hide each other. Name the case by its condition (`minus one`, `empty list`), not its ordinal; whether the names
  are unique is checked by running the suite and reading the ids.
- **Several assertions on one behavior report together.** `assertAll`, `expect.soft`, `t.Error`, and `EXPECT_*` show
  every failed assertion in one run; a hard abort (`t.Fatal`, `require`, `ASSERT_*`) is for the point after which
  continuing is meaningless, such as a nil result the next line dereferences.
- **An expected value a reader would correct carries its reason in the message.** The signal is in the task or the
  commit message: the value departs from the specification or the method's documentation, it stays as an earlier
  release had it (`still`, `unchanged`, `as before`), or it is pinned rather than required. Write the reason into that
  assertion's message, naming the specification or the release, and leave the comment above the test without it. A
  reader of the failed build who knows the specification otherwise changes the expected value to what the
  specification says and makes the test green against the behavior it keeps.
- **Compare error semantics, not message strings.** Assert the exception type, the sentinel, or the code; match a
  message only on the part the behavior defines. A pinned message is a change detector for wording.
- **A wait that fails reports what it waited for and the last state it saw.** `Timed out after 60 s waiting for the
  pod to enter Running; last state Pending` is a report; `Timeout` is not.
- **One behavior per test.** The signal for a second behavior is an act after an assert: after asserting the output of
  one call on the unit, the test calls the unit again. Several assertions on the fields of one result are one behavior;
  a second call on an unrelated input is a second scenario, whose failure masks the first and whose name cannot say
  both. Split it, or parameterize. Where the relation between the calls is the behavior (the second call is a no-op, the
  second read is served from the cache, the retry succeeds, one transition of §4's state machine), the calls are one
  scenario and the name says which relation it establishes. The reviewer checks that the test fails when the claimed
  relation is violated: a cache test that also passes when the backend is queried twice, or an idempotency test that
  also passes when the second call changes the state, has established nothing. Several cases share one test only in
  the forms the next bullet allows.
- **Related cases.** Cases that differ in one value or one clause, a positive and a negative case, the neighbors of a
  boundary, the columns of a decision table, the partitions a fix moves, are written under four principles. Three
  words carry them. An *act* is one call on the unit, or one run of a harness over one input: one parse, one request,
  one compilation of one source, one validation of one batch. A loop over rows inside one test is one act per row. A
  *case* is an input with the outcome the test establishes for it; §4 counts the cases, and a run on the base commit
  (§1) shows which inputs the change moves. A *control* is an input that differs from a case in one respect and has
  the opposite outcome, and whose expectation holds on the base commit (with the check absent, where the change adds
  one). It shows that the case's outcome follows from the condition and not from the setup. In a fix that removes a
  false report, the case is the input that falls silent and its controls are the inputs that still report.

Two facts about an act belong to the harness, not to the test: whether one act reports every mismatch or stops at the
first, and whether it names a mismatch by content (a label, the source line, the expected text) or by position (a line
number, an index), for every kind of mismatch the test can produce. Learn them once per harness. The reference file says
them for a library this skill covers; the stack line of the repository's instructions (§0) or the harness's
documentation says them for any other. Where none says, break two cases on purpose and read what the report names, or
cite the harness's source by file and line, and propose the answer for the stack line under §0's condition. The
instructions may accept a form ahead of the harness, tests written as if it reported every mismatch or named each case,
and every principle below then takes the line's answer. A writer's preference for fewer tests is not such a line, and
neither is the shape of the neighboring tests. A test that asserts on the result of one act itself has no such fact to
learn: it uses the grouped form that reports every failure (*Several assertions on one behavior report together*), each
with a message that names its case where the assertion cannot, or, where the library has none, one comparison of the
whole result reduced to the fields the behavior defines (§6). Where the behavior defines no order, it is compared as a
sorted list or a multiset, so that a duplicated entry still fails; a set fits only where the behavior leaves the count
of each entry open (§8). The reference file names the runner option that prints a long comparison whole.

  1. **Each case fails on its own, under a name of its own.** A failure of one case hides no other case, and the report
     names the failed case without the file. Cases that are separate acts are separate tests, the rows of one
     parameterized test, or subtests under one parent, and the runner names each. A loop inside one test hands each row
     to the runner as its own case, or asserts with a call that continues and names the row in its message
     (`t.Errorf("parse(%q) = %v, want %v", …)`); an assertion that stops the test hides the rows after the first
     failure, and no loop uses one. Cases that one act evaluates share that act only where it reports every mismatch and
     names each by content; then the cases of one rule may share one test, named for the rule, and cases of different
     rules are separate tests. Otherwise one act holds one case with its controls, and a second case of the same rule is
     a second test whose name adds the case's partition. A case and its controls count as one case: a control that fails
     shows the case's setup wrong, so one hiding the other loses nothing. Where the act names a case only by position
     for some kind of mismatch, give each case a label where the harness offers one. Where it offers none, the test's
     name is the only label; where the harness's source is in the repository being changed, propose the label to the
     user as a change to the harness, unless the stack line records that it offers none. A name that joins the outcomes
     of two inputs with `and` or `but` names two tests. The reviewer checks: with two cases of the test broken, the
     report names both, or the test holds one case; the two facts of the harness are cited from the reference, the stack
     line, a run, or the harness's source; a form ahead of the harness is backed by the instructions and not by the
     writer or the neighbors; every case a report names only by position carries a label where the harness offers one.
  2. **The reader sees each input whole, and the difference between two cases on one line.** Write what related cases
     share once: in one act's input where principle 3 puts the cases there; in a helper beside the tests that takes the
     varying value; as the rows of one table; or in the engine's per-test fixture, for the part no expectation depends
     on (§8, §9). Repeat a setup only where a reader takes it in without comparing two bodies, as §12's *Three behaviors
     in one test* repeats one deposit; a document or a source of several lines is not that short, whether one line
     differs or many, since copies of it state the difference nowhere and drift apart. A new helper that builds what an
     existing helper builds, the same client, fixture, or document with a few settings or return values different, is
     the copy one level up, however many lines differ: give the existing helper the differences as arguments or options,
     have both callers use one body, and keep the existing tests' expectations (§9). Those arguments are settings and
     values of the object the helper builds; a source or a document the expectation depends on stays out of them, and
     the rest of this principle says what a helper may take there. A helper that builds a textual input takes a value
     the input's grammar has a slot for (`configWithTimeout("-1")`, one literal in a query or a request body), sets or
     omits one key of a record (`orderWithout("address")`), or wraps one whole fragment the test writes out in fixed
     text no expectation depends on (`lintInMethod(body)`). It never assembles the input from two or more pieces of
     syntax, and never splices a piece into text the expectation depends on: a query built from clauses, or a source
     built from a type parameter list, a statement, and a marker, shows the reader the input only after the helper has
     run. Cases that differ in the structure of the input each write it out whole, or stand side by side in one act's
     input under principle 3; the copy is the price of an input the reader sees whole. An example-based case carries its
     input and its outcome as literals; a property-based test shows its generator and its property, and its failure
     carries the reproducer (§4). A relation test shows its input, the two results it compares, and the relation (§4).
     The reviewer checks: no two cases have to be compared line by line to find what differs; every line the expectation
     depends on is in the test body in one piece; every argument of a helper that builds an input is a value, one key of
     a record, or the one whole fragment the helper wraps; no two helpers in the file build the same thing with a few
     lines different.
  3. **A case that expects nothing stands with a control that expects something.** Silence establishes nothing on its
     own, since it may come from the setup rather than from the rule. A silent case (nothing rejected, nothing reported)
     has a nearest control that reports, and the two share one act's input where the unit evaluates several inputs in
     one act and each on its own; otherwise they reach their setup through one helper. An act evaluates its inputs on
     their own where each has the outcome it would have alone: an atomic batch that rolls back the valid record with the
     rejected one does not, and neither does a compilation where one declaration changes what the compiler infers for
     the next; there the inputs are separate cases. Where the unit takes one input per act (a parser, a statement sent
     to a database), the case and its control are separate acts, and principle 1 places them. A control is not a
     redundant case: §4's rule on a second value from one class does not reach an input whose expectation holds on the
     base commit. A rewrite keeps every input of the tests as it found them, a second value from one class included, and
     each outcome asserted on that input unless the change alters it. A new case joins an existing test only where every
     input of that test is a control of the new case, with the existing expectations unchanged; a test that already
     holds a case of its own takes no second case under an act that stops at the first mismatch (principle 1), and the
     new test carries controls of its own. The reviewer checks: every control differs from its case in one respect and
     its expectation holds on the base commit; with the other inputs removed from the act, each expectation still holds;
     a rewrite dropped no input of the tests as it found them, and no outcome asserted on that input that the change
     does not alter.
  4. **The form follows the assertions.** Cases that run the same assertions are the rows of one table, the arguments
     of one parameterized test, or separate tests on one helper, and the file's neighbors choose among these (§9).
     Cases that need different assertions, one expecting a throw and one a returned value, are separate tests or
     subtests on one helper, or one table for each kind: a row field that selects the assertion is the condition that
     decides whether an assertion runs (§6). A table whose column can state only a weaker expectation than the case
     has, such as a boolean that means some error was returned, does not take that case; the case goes beside the
     table, and the table keeps its rows and its assertions (§9). A test whose act and assertions are those of a
     parameterized test in the same change is a row of that test, even where its input was written to hold a case
     beside its control (principle 3); the row's name says how its input differs. The reviewer checks: no row field or
     flag selects which assertion a case runs; no case joined a table that asserts less than the case needs; no test
     of the change repeats the act and assertions of a parameterized test of the change with another input.

## 8. Determinism

A flaky test is neither retried until green nor deleted; it is diagnosed, and the code under test is inspected
before the test is. Each cause below has one fix, and every cause but the last is visible in the file.

| Cause | In the file | Fix |
| --- | --- | --- |
| Waiting on a fixed delay | `sleep`, `Thread.sleep`, `setTimeout` used as a wait | Poll or await the condition, with the wait message of §7 |
| Shared mutable state | A static or class-level field a test writes; a fixture mutated in place; rows or files left behind | A per-test fixture; teardown; the random-order run below |
| The wall clock | `now()`, `Date()`, `time.Now()` read by the code under test | Inject the clock |
| Unseeded randomness | `random()` with no seed, in the test or the code | Inject or fix the seed, and print it on failure |
| The network or the platform | A real host name; a port; a locale, timezone, or path separator assumed | Fake the endpoint; pin the locale and timezone; build paths |
| Iteration order of an unordered collection | A `set` or hash map compared as a sequence | Sort before comparing; compare as a set only where the behavior leaves the count of each element open, since a set passes a duplicate |
| Exact floating-point equality | `==` on a computed float | Compare within a tolerance the specification allows |
| An assertion range that excludes valid outputs | `elapsed < 100ms`; a bound tighter than the specification | Widen to the specification's range, or assert the ordering rather than the duration |
| Order dependence | Not always visible | Run the suite in random order with the seed printed; fix by removing the shared state, never by pinning the order |

## 9. Organization and test data

- **DAMP over DRY.** The values an assertion depends on, the input that varies between cases and the expected value,
  appear in the test body, where the reader can check the test by inspection, since tests have no tests of their own. A
  property-based test and a relation test show instead what §7 lists for them. A value hidden in `setUp`, in a loop, or
  in a file the test reads without showing is a mystery guest. Helpers and per-test fixtures construct value objects and
  infrastructure, and the part that related cases share (a request skeleton, a fixture record, a document with one
  varying value) is infrastructure. Where it is too long to repeat, it is written once, in one of the forms §7 lists:
  one act's input that holds the cases, a helper that takes the varying value, a table, or the engine's fixture. What
  varies between the cases stays in the body: the one value where the cases differ in a value, and the whole input where
  they differ in its structure, whatever kind of text the input is (§7). A helper that hides the input or the
  expectation is the mystery guest; one that hides the incidental part is not. A constant the expectation depends on is
  not incidental: the balance of 5 that makes a withdrawal of 6 fail stays visible, as an argument or in the helper's
  name, `accountWithBalance(5)`. A validation helper asserts one conceptual fact.
- **A new test takes the shape of its neighbors.** Where the file writes one case per method, several cases in one
  source, or rows of a table, the new test does the same, since a file with two shapes is read twice. Where the
  neighbors' shape breaks §7, the skill wins: the new test takes the form §7 asks for. The usual such shapes are several
  cases in one act that stops at the first mismatch, a loop whose assertion stops at the first failing row or whose
  report does not name the row, a long setup copied into every test, and a silent case kept apart from its control. The
  neighbors' shape is not a stack line that accepts a form ahead of the harness (§7). The neighbors stay as they are
  unless the task is to rewrite them, with one exception: the existing test of the same rule. The new case joins it
  where §7's principle 3 lets the two share an act, or through a helper both now call, with the existing expectations
  unchanged and the name restated for the rule; otherwise the new test stands beside it and shares its setup through
  that helper. A reference file may name the ecosystem's idiom for a table and say which new cases join it; any other
  case goes beside the table in the smallest form that asserts what §5 to §7 ask, and the table keeps its rows.
- **A new test uses the helpers the file already has.** Read the helpers of the file, and of the package's shared test
  utilities, before writing one. Where an existing helper builds the same setup except for some values, settings, or
  return values, give it those as arguments or options and have the old callers keep calling it, so that the existing
  tests stay as they are. An argument is a setting or a value, never a piece of a source or a document the expectation
  depends on (§7). Two helpers that build the same thing with a few lines different are the copied setup of §7 one level
  up, however many lines differ: the reader compares the bodies to learn which one a test needs. This holds for a helper
  the change itself added beside an existing one. A helper that assembles an input from pieces of syntax (§7) is neither
  called by the new test nor copied: the new test writes its input out whole, and leaves that helper and its callers as
  they are.
- **A new test goes beside the nearest existing test of the unit it exercises**, in the file or directory named for
  the code under test, not in a file named for the ticket or the author. A test class splits when its fixture no
  longer serves every test in it; a fixture with fields only some tests use is the signal.
- **A test, or another member that ordinary changes add, is added or removed by a change to its own files.** Ordinary
  changes add tests, cases, and fixture files, and in many repositories migrations or route handlers. A place that lists
  or counts members kept in other files breaks this. Such places include a count asserted in a test, as in
  `assert len(list(FIXTURES.glob("*.json"))) == 12`, and a suite's hand-written list of test classes. Others are an
  index file that imports every test, a manifest of the cases, and the next free number of a test case. Two changes in
  flight that each add a member conflict there, and a count that no longer matches names no member. Where the list is
  how the tests run, a test left out of it stops running, and no failure names it. The table of a parameterized test
  holds its cases rather than pointing at them, so it is not such a place. Let the harness find the tests by its naming
  convention or a directory scan. Where a test has to know the set, it enumerates the set as §4's rule on an open set
  asks. Where a count guarded a selection by a pattern, the test checks the selection as §5's row *A check over every
  member of a set the test selects by a glob, a path, or a package name* asks. A count of members is not a value the
  behavior defines, so that check replaces it without weakening the assertion. Two kinds of list stay. The first is the
  registration that a harness, a build tool, or a framework requires because its configuration discovers nothing. The
  build file shows this: no glob, `autotests = false` in `Cargo.toml`, or `add_test` without `gtest_discover_tests`. The
  second is a list that the specification fixes or that records a reviewed interface, such as the codes a protocol
  defines or an API snapshot. It changes only when the specification or the interface changes.
- **Arrange, act, assert**, in that order, once. The act is the call on the unit, or the sequence of calls whose
  relation is the behavior (§7); §7's one-behavior rule follows from it.

## 10. What you can decide from the diff, and what needs a run

The rules above fall into four buckets, and a review says which bucket each finding sits in.

| Bucket | Rules | What it takes |
| --- | --- | --- |
| **From the diff** | The shapes of §5; the robustness rules of §6; the report rules of §7; the file-visible causes of §8; placement and DAMP of §9; the shared places that §9's rule on adding a test names; the boundary cases of §4 | Reading the test file and the diff, and the build file for §9's shared places |
| **A run of the suite, or a citation of the harness** | Red on the base commit; the random-order run; the run that starts from the state an earlier version left behind, or the run of the documented remedy on it, where no test starts from it (§3); the runs of a replaced mechanism's failures on its replacement, with both durations and outputs (§3); for a setting that now reaches another consumer, the names that consumer shares with the old ones, each cited by the file and line that reads it, and its run with a value users pass for the old ones, where no test calls, renders, or parses it with that value (§3); the other limits on the work a changed limit bounds, each cited by the file and line that sets it (§4); the uniqueness of parameterized names; a property test's reproducer; which inputs of a test are cases and which are controls, settled on the base commit (§7); whether one act reports every mismatch and names each case by content, for each kind of mismatch, where no reference, stack line, or documentation of the harness records it: the run with two cases broken, or the harness's source cited by file and line | A run you make and whose output you paste, or the file and line you cite |
| **A tool's verdict** | The mutation verdict, read as the tool defines it; coverage as the non-signal it is | The tool's own report, scoped to the diff |
| **A judgment** | The partition set against the specification; the rule a bug broke and the axes it depends on, or why §4 lets the explicit case alone be the test; the transformation and the mapping of a relation against the specification, and the step where a defect would break it (§4); the three reasons to leave the real dependency; whether a flaky fix belongs in the code; whether a surviving mutant is equivalent; the level choice of §3; whether the cases of one test belong to one rule, and whether one act evaluates each of its inputs on its own (§7) | Made from the specification, the code, and the repository's conventions, and stated in the pull request in a sentence each only where a reviewer reading the diff would decide otherwise. A question only where an unresolved ambiguity would change the expected behavior, the scope, or the test strategy. A surviving mutant is a candidate gap the writer settles: a missing or weak test where it changes behavior the specification defines, an equivalent mutant explained in the pull request where it does not, and an unresolved one reported as such |

## 11. Review checklist

Run this over a test you wrote or one you are reviewing.

- Which production change would make this test fail, and is it a bug rather than a decision (§1)?
- For a regression test: was it seen red on the base commit (§1)?
- Is a bug fix tested over the rule the bug broke (§4)?
- Does every relation that stands in for an expected value carry what §4's relation bullet asks of it (§4)?
- Can the change alter behavior at all? If not, is no test written for it; if it is a dependency bump, a
  regeneration, or a build change, does the pull request name the surface the green suite covers (§3)?
- For a change made for speed or memory, is the behavior preserved asserted, is the improvement measured where the
  repository measures or reported with its conditions, and is no wall-clock bound in a functional test (§3)?
- Is the level the smallest at which the behavior is observable through the unit's interface, and where it differs
  from the neighboring tests' or a larger owed test is not added, does the pull request say why (§3)?
- Does every existing test whose expectation moved assert the behavior that moved, and where its hunk does not show
  which, does the pull request name it (§3)?
- Does a small test mock the boundary the change altered (§3)?
- Where the change reads or replaces state an earlier version left behind, does a test or a run start from a copy
  taken from that version, with the outcome named: keeps working, migrates, or fails naming the remedy? Where the
  project does not automate the transition, is the documented remedy shown run on that state (§3, §4)?
- Where the change replaces a mechanism that waits or retries, are the fault the old one met most often and, for a loop,
  the fault on which one attempt waits longest run on the new one, each attempt counted at its call's own timeout and a
  deadline with its overrun (§3)?
- Does the pull request state both durations and both outputs, and does a later failure get a deadline that holds at
  the old time to fail, last attempt included, and a quieter one the old output back, or a reason (§3)?
- Where an existing setting now reaches another consumer, are the names it shares with the old consumers listed, and
  does a test or a run give it a value meant for the old ones, not only the documented example, with the effect
  asserted and, where the fix keeps that value out, the §7 control (§3)?
- Is there one case per partition the stopping rule of §4 counts, as a test of its own or in a form §7 allows, each
  invalid partition alone, and a case at each boundary and its neighbors (§4)?
- Where the change sets or moves a limit, is there a case just past each other limit on the same work, and one showing
  that the inner limit fires first at the defaults (§4)?
- Where another argument can influence the changed behavior, is it varied, one case per partition the behavior
  distinguishes, and would each fail with the changed behavior wrong for that value alone (§4)?
- Does the change add a member to an open set, and does a test enumerate the set from the code, rather than compare
  it with a count or a list written by hand, where ordinary changes add members (§4, §9)?
- Do the partitions come from the specification, or from the branches of the code, and is a partition named only where
  it is left untested or the specification leaves it open, in a place §4 lists?
- Any expected value computed by the code under test, other than a relation of §4, or pasted from its output (§5)?
- Any assertion on a value the test supplied, or on the mock where the call is not the behavior (§5)?
- Is the unit under test, or the collaborator the test names, replaced by a double (§5)?
- Any test whose only failure is an exception, where the contract defines a result, or whose assertion was weakened
  to pass (§5)?
- Where a test checks every member of a set it selects by a glob, a path, or a package name, does it fail when the
  selection misses a member, by comparing it with a second enumeration that does not reuse its pattern (§5)?
- Any verification of a query, of call order, or of `no more interactions` that the contract does not define (§6)?
- Any private name reached by reflection, a test-only export, or widened visibility (§6)?
- Any mock of a type the repository does not own (§6)?
- Any logic on the path to an assertion that §6 does not keep?
- Does the test name state the scenario and the outcome, or a location, or the outcomes of two inputs or scenarios
  joined by `and` or `but` (§7)?
- Does the assertion print the operands, in the framework's order (§7)?
- Do the grouping, error, and message forms come from the assertion library's reference, not the engine's (§0)?
- Was a stack line proposed only where the session established a fact about a harness that neither a reference nor the
  existing line records, and then to the user alone, never in a pull request or a review (§0)? Was an instructions file
  edited only after the user agreed, in its source where the file is generated, and was none created unasked (§0)?
- Does the message repeat the name or the values, or say only `failed` (§7)?
- Where an expected value would look wrong to a reader who knows the specification, does the message say why it is
  that value, rather than a comment (§7)?
- Does any comment above a test restate its name or rows, call an input a case or a control, or narrate the change;
  and does every remaining comment answer a question the name, the rows, and the report leave open (§7)?
- Does a test of the change share its act and assertions with a parameterized test of the change and differ only in
  its input, where a row of that test would do (§7)?
- Is there an act after an assert that starts an unrelated scenario (§7)?
- Does each case fail on its own, under its own name: is every case that is a separate act a test, a row, or a subtest,
  or under a continuing assertion that names the row; do cases share one act only where it reports every mismatch and
  names each by content, cited from the reference, the stack line, a run, or the harness's source; and where the tests
  are written as if the harness did either before it does, does the stack line say so (§7)?
- Is a case kept with its controls and counted as one case, and does every control differ from its case in one
  respect, with an expectation that holds on the base commit (§7)?
- Does a silent case share an act, or a helper, with a control that reports, and does each expectation of a shared act
  hold with the other inputs removed (§7)?
- Does the reader see each input whole and the difference on one line: no two cases compared line by line; every line
  the expectation depends on in the body in one piece; every argument of a helper that builds an input a value, one key
  of a record, or the one whole fragment it wraps; input and outcome as literals in an example-based case, the generator
  and the property in a property-based one, and the two results and the relation in a relation test (§7)?
- Does a row field or a flag select which assertion runs, or did a case join a table that asserts less than it needs
  (§7)?
- Where the act names a case only by position, does each case carry a label where the harness offers one (§7)?
- Did a rewrite drop an input of the tests as it found them, or an outcome asserted on that input that the change does
  not alter (§7)?
- Any sleep, wall-clock read, unseeded random, real host, or unordered collection compared as a sequence (§8)?
- Any expected value hidden in a fixture, a helper, or a file (§9)?
- Is the new test beside the existing tests of the same unit, in the shape of its neighbors unless that shape breaks
  §7, joined to the existing test of the same rule where §7 lets them share an act or a helper, and on the file's
  helpers rather than on a new one that builds what an existing one builds with a few lines different (§9)?
- Does adding or removing a test, or another member that ordinary changes add, edit a place that lists or counts
  members kept in other files, such as a count, a suite list, an index, or a manifest? If so, is it a registration a
  harness, a build tool, or a framework requires, or a list the specification or a reviewed interface fixes (§9)?
- For each finding: which of the four buckets, and what settles it there: the diff, a run or a citation of the
  harness, the tool's report, or a judgment, stated where a reviewer would decide otherwise (§10)?

## 12. Worked examples

### A mirror assertion

**Before**: the expected value is produced by the function under test, so the assertion holds whatever the function
does.

```java
@Test
void buildsTagQuery() {
    String expected = SearchQuery.build(Map.of("tag", "urgent"));
    assertEquals(expected, SearchQuery.build(Map.of("tag", "urgent")));
}
```

**After**: the expected value is a literal derived from the specification, the name states the scenario and the
outcome, and the assertion prints both operands when it fails.

```java
@Test
void aTagFilterRendersAsAQuotedTagClause() {
    assertEquals("tag:\"urgent\"", SearchQuery.build(Map.of("tag", "urgent")));
}
```

The production change that fails the second test is any change to how a tag renders. Nothing fails the first.

### Three behaviors in one test

**Before**: three scenarios, one name, and the second failure masked by the first.

```java
@Test
void withdraw() {
    account.deposit(usd(5));
    assertEquals(usd(5), account.withdraw(usd(5)));
    assertThrows(InsufficientFundsException.class, () -> account.withdraw(usd(1)));
    account.setOverdraftLimit(usd(1));
    assertEquals(usd(1), account.withdraw(usd(1)));
}
```

**After**: an act after an assert marked each split.

```java
@Test
void canWithdrawWithinBalance() {
    account.deposit(usd(5));
    assertEquals(usd(5), account.withdraw(usd(5)));
}

@Test
void cannotOverdrawWithoutALimit() {
    account.deposit(usd(5));
    assertThrows(InsufficientFundsException.class, () -> account.withdraw(usd(6)));
}

@Test
void canOverdrawUpToTheLimit() {
    account.deposit(usd(5));
    account.setOverdraftLimit(usd(1));
    assertEquals(usd(6), account.withdraw(usd(6)));
}
```

Each name now reads as a finding in the report, and a failure in the third leaves the first two green.

### Two cases that share a long setup

**Before**: two tests, the same document in each, one line different, and the difference stated nowhere.

```java
@Test
void aNegativeTimeoutIsRefused() {
    String config = """
        server:
          host: localhost
          port: 8080
          timeout: -1
        logging:
          level: info
        """;
    assertThrows(ConfigException.class, () -> Config.parse(config));
}

@Test
void aZeroTimeoutIsAccepted() {
    String config = """
        server:
          host: localhost
          port: 8080
          timeout: 0
        logging:
          level: info
        """;
    assertEquals(Duration.ZERO, Config.parse(config).timeout());
}
```

**After**: the document is built once, the varying value is the helper's argument, and each case carries its name, its
input, and its expected outcome on one line. The outcomes differ in kind, one throws and one returns, so the cases are
two methods. Cases that assert the same way may instead be the arguments of one parameterized test, and the file's
neighbors choose (§9).

```java
private static String configWithTimeout(String timeout) {
    return """
        server:
          host: localhost
          port: 8080
          timeout: %s
        logging:
          level: info
        """.formatted(timeout);
}

@Test
void aNegativeTimeoutIsRefused() {
    assertThrows(ConfigException.class, () -> Config.parse(configWithTimeout("-1")));
}

@Test
void aZeroTimeoutIsAccepted() {
    assertEquals(Duration.ZERO, Config.parse(configWithTimeout("0")).timeout());
}
```

The reviewer reads `-1` against `0` without comparing documents, a change to the document touches one place, and the
report still names each case.

### A case and its control in one act

The harness lints one source and matches each `// expect:` marker against a finding on the next line. A finding on a
line with no marker fails the test too, so a line without a marker expects no finding. The harness stops at the first
mismatch, and its report quotes the source line of that mismatch: the line under a marker that got no finding, or a
line with a finding no marker expects.

**Before**: the case and its control are two tests, and each carries its own copy of the class. The silent test
establishes the rule only while the reporting one fires on the same source, and nothing keeps the two sources the same.
One lint run could evaluate both, so they join whatever the length of the class (§7).

```java
@Test
void anUnusedLocalIsReported() {
    lint("""
        class Example {
          void run(int used) {
            // expect: unused-variable
            int unused = 1;
            System.out.println(used);
          }
        }
        """);
}

@Test
void aLocalThatIsReadIsNotReported() {
    lint("""
        class Example {
          void run(int used) {
            int read = 1;
            System.out.println(used);
            System.out.println(read);
          }
        }
        """);
}
```

**After**: one source holds the case beside its control, the name states the rule, and the reader sees the whole
program. A rule about fields would be a second test, since this act stops at the first mismatch.

```java
@Test
void aLocalIsReportedOnlyWhenNothingReadsIt() {
    lint("""
        class Example {
          void run(int used) {
            // expect: unused-variable
            int unused = 1;
            int read = 1;
            System.out.println(used);
            System.out.println(read);
          }
        }
        """);
}
```

### A comment the report needed

**Before**: the first sentence of the comment restates the name, the last labels a row for the reviewer, the row
headings restate the rows, and the middle sentence, the only fact the red-build reader lacks, is not in the report.

```java
/**
 * The size after clear is the size before it. This keeps the 2.4 behavior, not the
 * Collection contract, which asks for 0. The empty cache is the control.
 */
@ParameterizedTest
@CsvSource({
    // an empty cache
    "0, 0",
    // a cache with entries keeps its size
    "3, 3"})
void sizeAfterClearIsTheSizeBeforeIt(int entries, int expected) {
    LruCache cache = cacheWith(entries);
    cache.clear();
    assertEquals(expected, cache.size(), "size() after clear()");
}
```

**After**: no comment, and the reason for the value is in the message.

```java
@ParameterizedTest
@CsvSource({"0, 0", "3, 3"})
void sizeAfterClearIsTheSizeBeforeIt(int entries, int expected) {
    LruCache cache = cacheWith(entries);
    cache.clear();
    assertEquals(expected, cache.size(),
        "size() after clear(); 2.4 returns the size before clear as well, where Collection asks for 0");
}
```

A reader of the failed build who knows the contract would otherwise change the expected value to 0 and make the test
green against the behavior it keeps.

### A report that says nothing

**Before**: the container is a file, the name is a location, the assertion prints `true` and `false`, and the message
repeats the name.

```java
class EnsureBytesTest {
    @Test
    void testEnsureBytes() {
        assertTrue(stream.ensureBytes(-1) == 0, "testEnsureBytes failed");
    }
}
```

**After**: each fact in its slot. The failure line reads `PGStreamTest > aNegativeCountIsRefused` followed by
`ensureBytes(-1) ==> expected: <0> but was: <-1>`, and the reader knows the unit, the scenario, the input, and both
values without opening the file.

```java
class PGStreamTest {
    @Test
    void aNegativeCountIsRefused() {
        assertEquals(0, stream.ensureBytes(-1), "ensureBytes(-1)");
    }
}
```
