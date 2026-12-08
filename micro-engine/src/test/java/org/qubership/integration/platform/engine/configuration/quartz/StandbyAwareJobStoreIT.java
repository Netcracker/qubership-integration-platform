package org.qubership.integration.platform.engine.configuration.quartz;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.quartz.Job;
import org.quartz.JobBuilder;
import org.quartz.JobExecutionContext;
import org.quartz.JobExecutionException;
import org.quartz.JobKey;
import org.quartz.JobPersistenceException;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.SimpleScheduleBuilder;
import org.quartz.TriggerBuilder;
import org.quartz.spi.OperableTrigger;
import org.quartz.spi.TriggerFiredResult;
import org.qubership.integration.platform.engine.camel.scheduler.SchedulerProxy;
import org.qubership.integration.platform.engine.testutils.DisplayNameUtils;

import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayNameGeneration(DisplayNameUtils.ReplaceCamelCase.class)
class StandbyAwareJobStoreIT {
    private static final long WAIT_SECONDS = 10;
    private static final PostgresQuartzScheduler POSTGRES = new PostgresQuartzScheduler();
    private static final String EXECUTIONS = "executions";

    @BeforeAll
    static void startPostgres() throws Exception {
        POSTGRES.start();
    }

    @AfterAll
    static void stopPostgres() {
        POSTGRES.close();
    }

    @ParameterizedTest
    @EnumSource(Boundary.class)
    void shouldLeaveTheScheduledFireForAnActivePeerWhenEnteringStandby(Boundary boundary) throws Exception {
        var gate = new AcquisitionGate(boundary, new CountDownLatch(1), new CountDownLatch(1), new CompletableFuture<>());
        GatedJobStore.GATE.set(gate);
        Scheduler primary = POSTGRES.createScheduler(1, GatedJobStore.class);
        Scheduler peer = null;
        JobKey jobKey = JobKey.jobKey(UUID.randomUUID().toString());
        try {
            var primaryExecution = new CompletableFuture<Fire>();
            primary.getContext().put(EXECUTIONS, primaryExecution);
            var trigger = TriggerBuilder.newTrigger().withIdentity(jobKey.getName()).startNow()
                    .withSchedule(SimpleScheduleBuilder.simpleSchedule().withIntervalInHours(1).withRepeatCount(1))
                    .build();
            Date scheduled = primary.scheduleJob(JobBuilder.newJob(ProbeJob.class).withIdentity(jobKey).build(), trigger);
            var proxy = new SchedulerProxy(primary);
            proxy.start();

            assertTrue(gate.reached().await(WAIT_SECONDS, TimeUnit.SECONDS));
            proxy.suspendScheduler();
            assertTrue(primary.isInStandbyMode());
            gate.resume().countDown();

            assertEquals(0, gate.admitted().get(WAIT_SECONDS, TimeUnit.SECONDS),
                    "An instance in standby must leave the trigger available.");
            assertEquals(scheduled, primary.getTrigger(trigger.getKey()).getNextFireTime());

            var peerExecution = new CompletableFuture<Fire>();
            peer = POSTGRES.createScheduler(1);
            peer.getContext().put(EXECUTIONS, peerExecution);
            peer.start();

            assertEquals(new Fire(peer.getSchedulerInstanceId(), scheduled),
                    peerExecution.get(WAIT_SECONDS, TimeUnit.SECONDS));
            assertTrue(primary.isInStandbyMode());
            assertFalse(primaryExecution.isDone());
        } finally {
            gate.resume().countDown();
            try {
                if (peer != null) {
                    peer.shutdown(true);
                }
            } finally {
                try {
                    primary.deleteJob(jobKey);
                } finally {
                    primary.shutdown(true);
                    GatedJobStore.GATE.set(null);
                }
            }
        }
    }

    enum Boundary {
        ACQUIRE,
        FIRE
    }

    private record AcquisitionGate(Boundary boundary, CountDownLatch reached, CountDownLatch resume,
                                   CompletableFuture<Integer> admitted) {
        void awaitStandby() throws JobPersistenceException {
            reached.countDown();
            try {
                if (!resume.await(WAIT_SECONDS, TimeUnit.SECONDS)) {
                    throw new JobPersistenceException("The scheduler did not enter standby in time.");
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new JobPersistenceException("Interrupted while waiting for scheduler standby.", interrupted);
            }
        }
    }

    private record Fire(String instanceId, Date scheduledTime) {
    }

    public static class GatedJobStore extends StandbyAwareJobStore {
        private static final AtomicReference<AcquisitionGate> GATE = new AtomicReference<>();

        @Override
        public List<OperableTrigger> acquireNextTriggers(long noLaterThan, int maxCount, long timeWindow)
                throws JobPersistenceException {
            AcquisitionGate gate = GATE.get();
            if (gate != null && gate.boundary() == Boundary.ACQUIRE && !gate.admitted().isDone()) {
                gate.awaitStandby();
                List<OperableTrigger> acquired = super.acquireNextTriggers(noLaterThan, maxCount, timeWindow);
                gate.admitted().complete(acquired.size());
                return acquired;
            }
            return super.acquireNextTriggers(noLaterThan, maxCount, timeWindow);
        }

        @Override
        public List<TriggerFiredResult> triggersFired(List<OperableTrigger> triggers) throws JobPersistenceException {
            AcquisitionGate gate = GATE.get();
            if (gate != null && gate.boundary() == Boundary.FIRE && !gate.admitted().isDone()) {
                gate.awaitStandby();
                List<TriggerFiredResult> fired = super.triggersFired(triggers);
                gate.admitted().complete((int) fired.stream().filter(result -> result.getTriggerFiredBundle() != null).count());
                return fired;
            }
            return super.triggersFired(triggers);
        }
    }

    public static class ProbeJob implements Job {
        @Override
        public void execute(JobExecutionContext context) throws JobExecutionException {
            try {
                @SuppressWarnings("unchecked")
                var executions = (CompletableFuture<Fire>) context.getScheduler().getContext().get(EXECUTIONS);
                executions.complete(new Fire(context.getScheduler().getSchedulerInstanceId(), context.getScheduledFireTime()));
            } catch (SchedulerException failure) {
                throw new JobExecutionException(failure);
            }
        }
    }
}
