package br.com.mangatracker.sync.persistence;

import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
record TrackingPolicy(int batchSize, Duration active, Duration monthly, Duration hiatus) {
    TrackingPolicy(@Value("${tracker.sync.batch-size:20}") int batchSize,
                   @Value("${tracker.sync.interval:PT15M}") Duration active,
                   @Value("${tracker.sync.monthly-interval:PT12H}") Duration monthly,
                   @Value("${tracker.sync.hiatus-interval:P7D}") Duration hiatus) {
        if (batchSize < 1 || batchSize > 100) {
            throw new IllegalArgumentException("tracker.sync.batch-size must be between 1 and 100");
        }
        if (active.compareTo(Duration.ofMinutes(15)) < 0 || active.compareTo(Duration.ofHours(1)) > 0
                || monthly.isNegative() || monthly.isZero() || hiatus.isNegative() || hiatus.isZero()) {
            throw new IllegalArgumentException("Invalid tracking intervals");
        }
        this.batchSize = batchSize;
        this.active = active;
        this.monthly = monthly;
        this.hiatus = hiatus;
    }
}
