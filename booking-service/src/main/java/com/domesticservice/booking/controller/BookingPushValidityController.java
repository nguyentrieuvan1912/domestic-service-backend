package com.domesticservice.booking.controller;
import com.domesticservice.booking.repository.BookingPushValidityRepository;
import com.domesticservice.booking.service.MatchingNotificationEligibility;
import java.util.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.bind.annotation.*;
@RestController @RequestMapping("/api/v1/booking/internal")
public class BookingPushValidityController {
    private final BookingPushValidityRepository repository;
    private final MatchingNotificationEligibility matching;
    private final String key;
    public BookingPushValidityController(BookingPushValidityRepository repository, MatchingNotificationEligibility matching,
                                         @Value("${INTERNAL_SERVICE_TOKEN:}") String key){
        this.repository=repository;this.matching=matching;this.key=key;
    }
    @PostMapping("/push-validity") public Map<String,Object> valid(@RequestHeader(value="X-Service-Key",required=false) String supplied,@RequestBody Map<String,Object> data){
        if(key.isBlank()||supplied==null||!MessageDigest.isEqual(key.getBytes(StandardCharsets.UTF_8),supplied.getBytes(StandardCharsets.UTF_8)))throw new ResponseStatusException(HttpStatus.FORBIDDEN,"Không được phép.");
        if (!(data.get("userId") instanceof Number user)) return Map.of("valid", false);
        if ("NEW_JOB_AVAILABLE".equals(data.get("type"))) {
            if (Boolean.TRUE.equals(data.get("directInvitation"))) {
                return Map.of("valid", data.get("bookingId") instanceof Number booking
                    && data.get("startsAt") instanceof String startsAt && data.get("expiresAt") instanceof String deadline
                    && matching.pendingInvitationStaff(booking.longValue(), startsAt, deadline).contains(user.longValue()));
            }
            return Map.of("valid", data.get("bookingId") instanceof Number booking && data.get("startsAt") instanceof String startsAt
                && matching.valid(booking.longValue(), startsAt, user.longValue()));
        }
        return Map.of("valid", repository.valid(data, user.longValue()));
    }
}
