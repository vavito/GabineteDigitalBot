package br.com.gabinetedigital.activity;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(prefix="app.calendar-activities",name="enabled",havingValue="true")
public class ActivityPoller {
    private final ScheduledActivityService activities;
    public ActivityPoller(ScheduledActivityService activities){this.activities=activities;}
    @Scheduled(fixedDelayString="${app.calendar-activities.sync-delay-ms:5000}")
    public void synchronize(){activities.synchronizeBatch();}
}
