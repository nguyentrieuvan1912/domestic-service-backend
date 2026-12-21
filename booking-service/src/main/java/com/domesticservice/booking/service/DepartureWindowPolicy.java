package com.domesticservice.booking.service;

import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import org.springframework.http.HttpStatus;
import static com.domesticservice.booking.service.BookingOperationsService.ZONE;
import static com.domesticservice.booking.service.BookingOperationsService.error;

/**
 * Controls when staff may start travelling to the customer's address:
 * - Unlocked strictly within 1 hour before shift start.
 * - Considered a no-show (auto-cancel + warning) if not started by graceMinutes (30m) after shift start.
 */
final class DepartureWindowPolicy {

    static final Duration UNLOCK_BEFORE_START = Duration.ofHours(1);
    static final int DEFAULT_NO_SHOW_GRACE_MINUTES = 30;
    private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("HH:mm");

    private DepartureWindowPolicy() {}

    static Instant unlockAt(Instant startsAt) {
        return startsAt.minus(UNLOCK_BEFORE_START);
    }

    static boolean isUnlocked(Instant startsAt, Instant now) {
        return !now.isBefore(unlockAt(startsAt));
    }

    static void validateEarlyUnlock(Instant startsAt, Instant now) {
        Instant unlock = unlockAt(startsAt);
        if (now.isBefore(unlock)) {
            String unlockTime = HH_MM.format(unlock.atZone(ZONE));
            throw error(HttpStatus.CONFLICT,
                "Chưa đến thời gian bắt đầu di chuyển. Nút bắt đầu di chuyển chỉ mở khóa từ "
                + unlockTime + " (trước giờ bắt đầu ca 1 giờ).");
        }
    }

    static boolean isNoShowOverdue(Instant startsAt, Instant now, int graceMinutes) {
        int safeGrace = Math.max(0, graceMinutes);
        return !startsAt.plusSeconds(safeGrace * 60L).isAfter(now);
    }
}
