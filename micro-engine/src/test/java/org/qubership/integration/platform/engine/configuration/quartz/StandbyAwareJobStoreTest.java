package org.qubership.integration.platform.engine.configuration.quartz;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayNameGeneration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.quartz.Job;
import org.quartz.JobBuilder;
import org.quartz.impl.jdbcjobstore.DriverDelegate;
import org.quartz.impl.jdbcjobstore.SimpleSemaphore;
import org.quartz.impl.triggers.SimpleTriggerImpl;
import org.quartz.spi.ThreadExecutor;
import org.qubership.integration.platform.engine.testutils.DisplayNameUtils;

import java.sql.Connection;
import java.util.Date;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static org.quartz.impl.jdbcjobstore.Constants.STATE_ACQUIRED;
import static org.quartz.impl.jdbcjobstore.Constants.STATE_BLOCKED;
import static org.quartz.impl.jdbcjobstore.Constants.STATE_EXECUTING;
import static org.quartz.impl.jdbcjobstore.Constants.STATE_WAITING;

@ExtendWith(MockitoExtension.class)
@DisplayNameGeneration(DisplayNameUtils.ReplaceCamelCase.class)
class StandbyAwareJobStoreTest {
    private static final long ACQUISITION_LIMIT = 30_000;
    private static final long FIRE_TIME = 20_000;

    private final StandbyAwareJobStore store = new StandbyAwareJobStore() {
        @Override
        protected Connection getNonManagedTXConnection() {
            return connection;
        }

        @Override
        protected DriverDelegate getDelegate() {
            return delegate;
        }
    };

    @Mock
    Connection connection;

    @Mock
    DriverDelegate delegate;

    @BeforeEach
    void configureStore() {
        store.setLockHandler(new SimpleSemaphore());
        store.setAcquireTriggersWithinLock(true);
        store.setThreadExecutor(new ThreadExecutor() {
            @Override
            public void execute(Thread thread) {
                // Keep background Quartz threads stopped during unit tests.
            }

            @Override
            public void initialize() {
                // No background threads to initialize.
            }
        });
    }

    @Test
    void shouldScanForTriggersOnlyWhenActive() throws Exception {
        assertEquals(List.of(), store.acquireNextTriggers(ACQUISITION_LIMIT, 1, 0));
        verifyNoInteractions(connection, delegate);

        store.schedulerStarted();
        store.acquireNextTriggers(ACQUISITION_LIMIT, 1, 0);
        verify(delegate).selectTriggerToAcquire(eq(connection), eq(ACQUISITION_LIMIT), anyLong(), eq(1));

        store.schedulerPaused();
        assertEquals(List.of(), store.acquireNextTriggers(ACQUISITION_LIMIT, 1, 0));
        verify(delegate, times(1)).selectTriggerToAcquire(eq(connection), eq(ACQUISITION_LIMIT), anyLong(), eq(1));

        store.schedulerResumed();
        store.acquireNextTriggers(ACQUISITION_LIMIT, 1, 0);
        verify(delegate, times(2)).selectTriggerToAcquire(eq(connection), eq(ACQUISITION_LIMIT), anyLong(), eq(1));
    }

    @Test
    void shouldReleaseReservationWhenFireArrivesAfterStandby() throws Exception {
        var trigger = new SimpleTriggerImpl("reserved", new Date(FIRE_TIME));
        trigger.setFireInstanceId("reserved-fire");
        trigger.computeFirstFireTime(null);
        store.schedulerResumed();
        store.schedulerPaused();

        assertEquals(List.of(), store.triggersFired(List.of(trigger)));
        assertEquals(new Date(FIRE_TIME), trigger.getNextFireTime());
        verify(delegate).updateTriggerStateFromOtherState(connection, trigger.getKey(), STATE_WAITING, STATE_ACQUIRED);
        verify(delegate).updateTriggerStateFromOtherState(connection, trigger.getKey(), STATE_WAITING, STATE_BLOCKED);
        verify(delegate).deleteFiredTrigger(connection, trigger.getFireInstanceId());
        verifyNoMoreInteractions(delegate);
    }

    @Test
    void shouldRecordFireAfterResuming() throws Exception {
        var job = JobBuilder.newJob(Job.class).withIdentity("scheduled-job").build();
        var trigger = new SimpleTriggerImpl("reserved", new Date(FIRE_TIME));
        trigger.setJobKey(job.getKey());
        trigger.computeFirstFireTime(null);
        when(delegate.selectTriggerState(connection, trigger.getKey())).thenReturn(STATE_ACQUIRED);
        when(delegate.selectJobDetail(connection, job.getKey(), null)).thenReturn(job);
        store.schedulerPaused();
        store.schedulerResumed();

        var fired = store.triggersFired(List.of(trigger));

        assertEquals(1, fired.size());
        var bundle = fired.getFirst().getTriggerFiredBundle();
        assertNotNull(bundle);
        assertEquals(new Date(FIRE_TIME), bundle.getScheduledFireTime());
        verify(delegate).updateFiredTrigger(connection, trigger, STATE_EXECUTING, job);
    }
}
