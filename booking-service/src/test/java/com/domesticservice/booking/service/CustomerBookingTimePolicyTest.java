package com.domesticservice.booking.service;

import java.time.*;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;

class CustomerBookingTimePolicyTest {
    private final Instant now=Instant.parse("2026-10-15T03:20:30Z");
    @Test void acceptsExactlyOneHourAndLater() {
        assertDoesNotThrow(()->CustomerBookingTimePolicy.validate(now.plusSeconds(3600),now));
        assertDoesNotThrow(()->CustomerBookingTimePolicy.validate(now.plusSeconds(5400),now));
    }
    @Test void rejectsJustBelowOneHourAndPast() {
        assertThrows(ResponseStatusException.class,()->CustomerBookingTimePolicy.validate(now.plusSeconds(3599),now));
        assertThrows(ResponseStatusException.class,()->CustomerBookingTimePolicy.validate(now.minusSeconds(1),now));
    }
    @Test void savingLaterMustRecheckTheSameStart() {
        Instant selected=now.plusSeconds(3600);
        assertThrows(ResponseStatusException.class,()->CustomerBookingTimePolicy.validate(selected,now.plusSeconds(1)));
    }
}
