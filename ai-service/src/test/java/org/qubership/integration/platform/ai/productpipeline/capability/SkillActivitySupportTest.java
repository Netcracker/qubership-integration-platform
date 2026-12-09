package org.qubership.integration.platform.ai.productpipeline.capability;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.qubership.integration.platform.ai.chat.ChatEvent;
import org.qubership.integration.platform.ai.chat.ToolSession;
import org.qubership.integration.platform.ai.chat.activity.ToolInvocationSink;

class SkillActivitySupportTest {

  @AfterEach
  void tearDown() {
    ToolInvocationSink.unbind();
    ToolSession.clear();
  }

  @Test
  void workerWithoutItsOwnTurnDoesNotEmitToOrUnbindAnotherTurn() {
    List<ChatEvent> a = new ArrayList<>();
    ToolInvocationSink.bind(a::add, null, "active-a");
    try {
      SkillActivitySupport.bindWorker("cip-design-executor", "missing-b");
      SkillActivitySupport.unbindWorker();
      assertTrue(a.isEmpty());
      assertTrue(SkillActivitySupport.captureTurnEmit("active-a").isPresent());
    } finally {
      ToolInvocationSink.unbind("active-a");
    }
  }

  @Test
  void explicitConversationNeverUsesAnotherActiveTurn() {
    ToolInvocationSink.bind(event -> {}, null, "active-a");
    try {
      assertTrue(SkillActivitySupport.captureTurnEmit("missing-b").isEmpty());
    } finally {
      ToolInvocationSink.unbind("active-a");
    }
  }

  @Test
  void explicitConversationFindsItsOwnConcurrentTurn() throws Exception {
    List<ChatEvent> a = new ArrayList<>();
    List<ChatEvent> b = new ArrayList<>();
    ToolInvocationSink.bind(a::add, null, "active-a");
    Thread other = new Thread(() -> ToolInvocationSink.bind(b::add, null, "active-b"));
    other.start();
    other.join();
    try {
      SkillActivitySupport.captureTurnEmit("active-b").orElseThrow().accept(ChatEvent.token("b"));
      assertTrue(a.isEmpty());
      assertEquals(List.of(ChatEvent.token("b")), b);
    } finally {
      ToolInvocationSink.unbind("active-b");
      ToolInvocationSink.unbind("active-a");
    }
  }

  @Test
  void bindWorkerBindsTheConversationAndRestoresTheOuterOne() {
    ToolSession.bind("conv-outer");
    SkillActivitySupport.bindWorker("cip-design-executor", "conv-design-exec");
    assertEquals("conv-design-exec", ToolSession.resolveConversationId());

    SkillActivitySupport.unbindWorker();

    assertEquals("conv-outer", ToolSession.resolveConversationId());
  }

  @Test
  void nestedWorkerBindsRestoreInStackOrder() {
    ToolSession.bind("conv-outer");
    SkillActivitySupport.bindWorker("cip-design-executor", "conv-a");
    SkillActivitySupport.bindWorker("cip-design-executor", "conv-b");

    SkillActivitySupport.unbindWorker();
    assertEquals("conv-a", ToolSession.resolveConversationId());
    SkillActivitySupport.unbindWorker();
    assertEquals("conv-outer", ToolSession.resolveConversationId());
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = "skill:parent-a")
  void shouldPreserveThePreviousTurnParentWhenWorkerActivityEnds(String previousParentSkillId)
      throws Exception {
    List<ChatEvent> previousTurn = new ArrayList<>();
    List<ChatEvent> workerTurn = new ArrayList<>();
    ToolInvocationSink.bind(previousTurn::add, previousParentSkillId, "conv-a");
    try (var worker = Executors.newSingleThreadExecutor()) {
      Optional<String> restoredParent = worker.submit(() -> {
        ToolSession.bind("conv-a");
        try {
          SkillActivitySupport.bindWorker(
              "cip-design-executor", Optional.of(workerTurn::add), "conv-b");
          try {
            ToolInvocationSink.onInvoke("runOnce");
          } finally {
            SkillActivitySupport.unbindWorker();
          }
          assertEquals("conv-a", ToolSession.resolveConversationId(), "restored worker conversation");
          Optional<String> parent = ToolInvocationSink.currentParentSkillId();
          ToolInvocationSink.onInvoke("afterWorker");
          return parent;
        } finally {
          ToolSession.clear();
        }
      }).get(5, TimeUnit.SECONDS);

      assertAll(
          () -> assertEquals(Optional.ofNullable(previousParentSkillId), restoredParent,
              "restored turn parent"),
          () -> assertEquals(
              List.of(ChatEvent.step("tool:afterWorker", "tool", "running", "afterWorker",
                  previousParentSkillId)),
              previousTurn,
              "previous turn activity"),
          () -> assertEquals(
              List.of(
                  ChatEvent.skillStep("cip-design-executor", "running"),
                  ChatEvent.step("tool:runOnce", "tool", "running", "runOnce",
                      "skill:cip-design-executor")),
              workerTurn,
              "worker turn activity"),
          () -> assertEquals(Optional.empty(), SkillActivitySupport.captureTurnEmit("conv-b"),
              "released worker turn"));
    } finally {
      ToolInvocationSink.unbind("conv-b");
      ToolInvocationSink.unbind("conv-a");
    }
  }

  @Test
  void bindParentsEmitsSkillRunningOnTheBoundTurnSink() {
    List<ChatEvent> out = new ArrayList<>();
    ToolInvocationSink.bind(out::add);
    try {
      SkillActivitySupport.bindParents("cip-design-planner");
    } finally {
      SkillActivitySupport.clearParents();
      ToolInvocationSink.unbind();
    }

    assertTrue(
        out.stream()
            .anyMatch(
                event ->
                    event instanceof ChatEvent.Step step
                        && "skill".equals(step.kind())
                        && "Planning the implementation".equals(step.label())
                        && "running".equals(step.status())),
        () -> "expected a kind=skill running step from bindParents, got: " + out);
  }

  @Test
  void wrapTerminalPrependsCompletedSkillForCandidateOutcome() {
    CapabilitySignal.Completed completed =
        new CapabilitySignal.Completed(StageOutcome.of(StageOutcomeClass.CANDIDATE, "ok"));
    List<CapabilitySignal> wrapped =
        SkillActivitySupport.wrapTerminal("brainstorming", List.of(completed));

    assertEquals(2, wrapped.size());
    CapabilitySignal.SkillProgress skill =
        assertInstanceOf(CapabilitySignal.SkillProgress.class, wrapped.get(0));
    assertEquals("brainstorming", skill.skillId());
    assertEquals("completed", skill.status());
    assertEquals(completed, wrapped.get(1));
  }

  @Test
  void wrapTerminalMarksContractFailureAsSkillError() {
    CapabilitySignal.Completed completed =
        new CapabilitySignal.Completed(
            StageOutcome.of(StageOutcomeClass.CONTRACT_FAILURE, "bad"));
    List<CapabilitySignal> wrapped =
        SkillActivitySupport.wrapTerminal("cip-requirement-analyzer", List.of(completed));

    CapabilitySignal.SkillProgress skill =
        assertInstanceOf(CapabilitySignal.SkillProgress.class, wrapped.get(0));
    assertEquals("error", skill.status());
  }

  @Test
  void bindWorkerLooksUpTheTurnSinkByConversationId() {
    List<ChatEvent> out = new ArrayList<>();
    ToolInvocationSink.bind(out::add, null, "conv-design-exec");
    try {
      SkillActivitySupport.bindWorker("cip-design-executor", "conv-design-exec");
    } finally {
      SkillActivitySupport.unbindWorker();
      ToolInvocationSink.unbind();
    }

    assertTrue(
        out.stream()
            .anyMatch(
                event ->
                    event instanceof ChatEvent.Step step
                        && "skill".equals(step.kind())
                        && "Executing the plan".equals(step.label())
                        && "running".equals(step.status())),
        () -> "expected skill running after bindWorker by conversation id, got: " + out);
  }

  @Test
  void unbindWorkerClearsABindLookedUpByConversationId() {
    List<ChatEvent> out = new ArrayList<>();
    ToolInvocationSink.bind(out::add, null, "conv-design-exec");
    SkillActivitySupport.bindWorker("cip-design-executor", "conv-design-exec");
    SkillActivitySupport.unbindWorker();
    ToolInvocationSink.unbind();

    assertTrue(
        ToolInvocationSink.currentEmit().isEmpty(),
        "expected the conversation lookup bind to be undone");
  }
}
