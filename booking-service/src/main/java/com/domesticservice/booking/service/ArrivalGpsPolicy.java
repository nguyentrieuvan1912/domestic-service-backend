package com.domesticservice.booking.service;

import java.util.*;
import org.springframework.http.HttpStatus;
import static com.domesticservice.booking.service.BookingOperationsService.error;

/**
 * Verifies that the assigned staff member is physically within 100m of the
 * customer's address before confirming arrival ("Đã đến nhà gia chủ").
 */
final class ArrivalGpsPolicy {

    static final double MAX_ARRIVAL_RADIUS_METERS = 100.0;
    private static final double EARTH_RADIUS_METERS = 6_371_000.0;

    private ArrivalGpsPolicy() {}

    static double distanceMeters(double lat1, double lng1, double lat2, double lng2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLng = Math.toRadians(lng2 - lng1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
            + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
            * Math.sin(dLng / 2) * Math.sin(dLng / 2);
        double c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
        return EARTH_RADIUS_METERS * c;
    }

    static Double readCoordinate(Map<String, Object> source, String... keys) {
        if (source == null || source.isEmpty()) return null;
        for (String key : keys) {
            Object raw = source.get(key);
            if (raw == null) continue;
            if (raw instanceof Number n) {
                double val = n.doubleValue();
                if (Double.isFinite(val)) return val;
            } else {
                String text = raw.toString().trim();
                if (!text.isEmpty()) {
                    try {
                        double val = Double.parseDouble(text);
                        if (Double.isFinite(val)) return val;
                    } catch (NumberFormatException ignored) {
                        return Double.NaN;
                    }
                }
            }
        }
        return null;
    }

    /**
     * Validates staff GPS coordinates against the customer's address coordinates.
     * Returns the measured distance in meters when the customer address has coordinates,
     * or empty when the booking address snapshot has no coordinates.
     */
    static Optional<Double> verify(Map<String, Object> addressSnapshot, Map<String, Object> requestBody) {
        Double customerLat = readCoordinate(addressSnapshot, "latitude", "lat");
        Double customerLng = readCoordinate(addressSnapshot, "longitude", "lng");
        if (customerLat == null || customerLng == null || Double.isNaN(customerLat) || Double.isNaN(customerLng)) {
            return Optional.empty();
        }
        Double staffLat = readCoordinate(requestBody, "latitude", "lat");
        Double staffLng = readCoordinate(requestBody, "longitude", "lng");
        if (staffLat == null || staffLng == null) {
            throw error(HttpStatus.BAD_REQUEST,
                "Vui lòng bật GPS để xác nhận bạn đang ở gần địa chỉ gia chủ (trong bán kính 100m).");
        }
        if (Double.isNaN(staffLat) || Double.isNaN(staffLng)
            || staffLat < -90.0 || staffLat > 90.0 || staffLng < -180.0 || staffLng > 180.0) {
            throw error(HttpStatus.BAD_REQUEST,
                "Tọa độ GPS không hợp lệ. Vui lòng thử xác định lại vị trí.");
        }
        double distance = distanceMeters(customerLat, customerLng, staffLat, staffLng);
        if (distance > MAX_ARRIVAL_RADIUS_METERS) {
            long rounded = Math.round(distance);
            throw error(HttpStatus.CONFLICT,
                "Vị trí hiện tại của bạn cách địa chỉ gia chủ khoảng " + rounded
                + "m (vượt quá bán kính cho phép 100m). Vui lòng di chuyển tới gần nhà khách để xác nhận đã đến nơi.");
        }
        return Optional.of(distance);
    }
}
