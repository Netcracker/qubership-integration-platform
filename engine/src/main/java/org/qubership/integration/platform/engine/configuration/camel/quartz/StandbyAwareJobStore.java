package org.qubership.integration.platform.engine.configuration.camel.quartz;

import org.quartz.JobPersistenceException;
import org.quartz.SchedulerException;
import org.quartz.impl.jdbcjobstore.JobStoreTX;
import org.quartz.spi.OperableTrigger;
import org.quartz.spi.TriggerFiredResult;

import java.util.List;

/**
 * Serializes local standby with trigger acquisition and firing. A trigger acquired before standby
 * remains available to other instances if this instance has yet to record the fire.
 */
public class StandbyAwareJobStore extends JobStoreTX {
    private final Object dispatchLock = new Object();
    private boolean inStandby = true;

    @Override
    public void schedulerStarted() throws SchedulerException {
        synchronized (dispatchLock) {
            super.schedulerStarted();
            inStandby = false;
        }
    }

    @Override
    public void schedulerResumed() {
        synchronized (dispatchLock) {
            super.schedulerResumed();
            inStandby = false;
        }
    }

    @Override
    public void schedulerPaused() {
        synchronized (dispatchLock) {
            super.schedulerPaused();
            inStandby = true;
        }
    }

    @Override
    public List<OperableTrigger> acquireNextTriggers(long noLaterThan, int maxCount, long timeWindow)
            throws JobPersistenceException {
        synchronized (dispatchLock) {
            return inStandby ? List.of() : super.acquireNextTriggers(noLaterThan, maxCount, timeWindow);
        }
    }

    @Override
    public List<TriggerFiredResult> triggersFired(List<OperableTrigger> triggers) throws JobPersistenceException {
        synchronized (dispatchLock) {
            if (!inStandby) {
                return super.triggersFired(triggers);
            }
        }
        // Quartz can retry the release during a database outage. Let lifecycle calls proceed independently.
        triggers.forEach(this::releaseAcquiredTrigger);
        return List.of();
    }
}
