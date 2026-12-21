package com.domesticservice.booking.service;

import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;

class ArrivalGpsPolicyTest {

    // 404 Quang Trung, Go Vap, HCMC
    private static final double HOME_LAT = 10.8312000;
    private static final double HOME_LNG = 106.6655000;
    private static final Map<String, Object> HOME_ADDRESS = Map.of(
        "latitude", HOME_LAT,
        "longitude", HOME_LNG
    );

    @Test
    void acceptsStaffAtExactAddressAndWithin100Meters() {
        var exact = ArrivalGpsPolicy.verify(HOME_ADDRESS, Map.of("latitude", HOME_LAT, "longitude", HOME_LNG));
        assertTrue(exact.isPresent());
        assertEquals(0.0, exact.get(), 0.01);

        // ~67m north (1 degree lat ≈ 111,195m -> 0.0006 deg ≈ 66.7m)
        var nearby = ArrivalGpsPolicy.verify(HOME_ADDRESS, Map.of("latitude", HOME_LAT + 0.0006, "longitude", HOME_LNG));
        assertTrue(nearby.isPresent());
        assertTrue(nearby.get() > 60 && nearby.get() < 75);

        // ~95m north (0.00085 deg ≈ 94.5m)
        var nearEdge = ArrivalGpsPolicy.verify(HOME_ADDRESS, Map.of("latitude", HOME_LAT + 0.00085, "longitude", HOME_LNG));
        assertTrue(nearEdge.isPresent());
        assertTrue(nearEdge.get() <= 100.0);
    }

    @Test
    void rejectsStaffOutside100MeterRadius() {
        // ~122m north (0.0011 deg ≈ 122.3m)
        var ex = assertThrows(ResponseStatusException.class,
            () -> ArrivalGpsPolicy.verify(HOME_ADDRESS, Map.of("latitude", HOME_LAT + 0.0011, "longitude", HOME_LNG)));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertNotNull(ex.getReason());
        assertTrue(ex.getReason().contains("100m"));
    }

    @Test
    void rejectsMissingOrInvalidStaffCoordinates() {
        var missing = assertThrows(ResponseStatusException.class,
            () -> ArrivalGpsPolicy.verify(HOME_ADDRESS, Map.of("status", "IN_PROGRESS")));
        assertEquals(HttpStatus.BAD_REQUEST, missing.getStatusCode());

        var outOfRange = assertThrows(ResponseStatusException.class,
            () -> ArrivalGpsPolicy.verify(HOME_ADDRESS, Map.of("latitude", 120.0, "longitude", HOME_LNG)));
        assertEquals(HttpStatus.BAD_REQUEST, outOfRange.getStatusCode());
    }

    @Test
    void skipsCheckGracefullyWhenBookingAddressHasNoCoordinates() {
        var result = ArrivalGpsPolicy.verify(Map.of("detailAddress", "Legacy address"), Map.of("status", "IN_PROGRESS"));
        assertTrue(result.isEmpty());
    }
}
