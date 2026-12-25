package com.sharecamera.common;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;

class UuidV7Test {

    @Test
    void hasVersion7AndRfcVariant() {
        UUID id = UuidV7.generate();

        assertThat(id.version()).isEqualTo(7);
        assertThat(id.variant()).isEqualTo(2);
    }

    @Test
    void laterTimestampsSortAfterEarlierOnes() {
        UUID earlier = UuidV7.generate(1_700_000_000_000L);
        UUID later = UuidV7.generate(1_700_000_000_001L);

        // PostgreSQL orders uuid by bytes, which matches the canonical string order.
        assertThat(earlier.toString()).isLessThan(later.toString());
    }
}
