package br.com.mangatracker.sync;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
class SynchronizationConfiguration {
    @Bean
    Clock synchronizationClock() {
        return Clock.systemUTC();
    }
}
