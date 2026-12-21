package com.domesticservice.booking.service;

import java.time.Instant;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;

class DepartureWindowPolicyTest {

    // Shift starts at 08:00+07:00 = 01:00:00Z
    private static final Instant SHIFT_START = Instant.parse("2026-12-20T01:00:00Z");

    @Test
    void locksDepartureBeforeOneHourPriorAndUnlocksAtExactBoundary() {
        // 06:59:59+07:00 -> locked
        var ex = assertThrows(ResponseStatusException.class,
            () -> DepartureWindowPolicy.validateEarlyUnlock(SHIFT_START, SHIFT_START.minusSeconds(3601)));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertNotNull(ex.getReason());
        assertTrue(ex.getReason().contains("07:00"));

        // 07:00:00+07:00 -> unlocked
        assertDoesNotThrow(() -> DepartureWindowPolicy.validateEarlyUnlock(SHIFT_START, SHIFT_START.minusSeconds(3600)));
        // 07:45:00+07:00 -> unlocked
        assertDoesNotThrow(() -> DepartureWindowPolicy.validateEarlyUnlock(SHIFT_START, SHIFT_START.minusSeconds(900)));
    }

    @Test
    void marksNoShowAtExact30MinutesPastShiftStart() {
        // 08:29:59 -> not yet overdue
        assertFalse(DepartureWindowPolicy.isNoShowOverdue(SHIFT_START, SHIFT_START.plusSeconds(29 * 60 + 59), 30));
        // 08:30:00 -> overdue (auto-cancel triggers)
        assertTrue(DepartureWindowPolicy.isNoShowOverdue(SHIFT_START, SHIFT_START.plusSeconds(30 * 60), 30));
        // 08:35:00 -> overdue
        assertTrue(DepartureWindowPolicy.isNoShowOverdue(SHIFT_START, SHIFT_START.plusSeconds(35 * 60), 30));
    }
}
