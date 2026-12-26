package com.sharecamera.config;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class ClockConfig {

    /** The time that decides the rate limit windows; a bean so tests can move it. */
    @Bean
    Clock systemClock() {
        return Clock.systemUTC();
    }
}
