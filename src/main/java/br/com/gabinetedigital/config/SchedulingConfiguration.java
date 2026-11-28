package br.com.gabinetedigital.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import java.time.Clock;

/** Keeps slow external work from delaying unrelated scheduled jobs. */
@Configuration
public class SchedulingConfiguration {
    @Configuration
    @EnableScheduling
    @ConditionalOnExpression("'${app.finance.maintenance.mode:}' != 'refresh-summary'")
    static class ScheduledTasks {}

    @Bean
    Clock applicationClock() { return Clock.systemUTC(); }

    @Bean
    ThreadPoolTaskScheduler taskScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(4);
        scheduler.setThreadNamePrefix("gabinete-scheduler-");
        scheduler.setWaitForTasksToCompleteOnShutdown(true);
        scheduler.setAwaitTerminationSeconds(10);
        return scheduler;
    }
}
