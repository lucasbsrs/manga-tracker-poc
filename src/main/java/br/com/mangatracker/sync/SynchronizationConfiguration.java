package br.com.mangatracker.sync;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
class SynchronizationConfiguration {
    @Bean
    ThreadPoolTaskScheduler chapterSyncScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setThreadNamePrefix("chapter-sync-");
        return scheduler;
    }

    @Bean
    Clock synchronizationClock() {
        return Clock.systemUTC();
    }
}
