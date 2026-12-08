package com.domesticservice.booking.service;

import com.domesticservice.booking.repository.BookingEventDispatcherSqlRepository;
import com.domesticservice.common.web.ServiceHttpClient;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;

@Service
public class MatchingNotificationEligibility {
    private final BookingEventDispatcherSqlRepository repository;
    private final BookingWorkflowService workflow;
    private final BookingOperationsService operations;

    public MatchingNotificationEligibility(BookingEventDispatcherSqlRepository repository, BookingWorkflowService workflow,
                                           BookingOperationsService operations) {
        this.repository = repository;
        this.workflow = workflow;
        this.operations = operations;
    }

    public boolean open(Map<String, Object> booking) {
        return "MODE_B".equals(booking.get("booking_mode")) && "MATCHING".equals(booking.get("status"))
            && Boolean.TRUE.equals(booking.get("pricing_confirmed")) && ((Number) booking.get("remaining")).intValue() > 0
            && ("CASH".equals(booking.get("payment_method")) || "PAID".equals(booking.get("payment_status")))
            && ((Timestamp) booking.get("starts_at")).toInstant().isAfter(Instant.now());
    }

    public Set<Long> recipients(Map<String, Object> booking, Set<Long> excluded) {
        Set<Long> recipients = new LinkedHashSet<>();
        for (var staff : operations.identityClient().list("/api/v1/identity/staff-directory", null)) {
            long staffId = ServiceHttpClient.userId(staff);
            if (!excluded.contains(staffId) && eligible(staffId, booking, staff)) recipients.add(staffId);
        }
        return recipients;
    }

    public boolean valid(long bookingId, String startsAt, long staffId) {
        var bookings = repository.dispatchFindBookings(bookingId);
        if (bookings.isEmpty()) return false;
        var booking = bookings.getFirst();
        if (!open(booking) || !((Timestamp) booking.get("starts_at")).toInstant().toString().equals(startsAt)
            || repository.dispatchFindBookingAssignments(Long.class, bookingId).contains(staffId)) return false;
        var profile = operations.identityClient().list("/api/v1/identity/staff-directory", null).stream()
            .filter(staff -> ServiceHttpClient.userId(staff) == staffId).findFirst();
        return profile.isPresent() && eligible(staffId, booking, profile.get());
    }

    public List<Long> pendingInvitationStaff(long bookingId, String startsAt, String deadline) {
        return repository.pendingInvitationStaff(bookingId, startsAt, deadline);
    }

    private boolean eligible(long staffId, Map<String, Object> booking, Map<String, Object> profile) {
        var preferences = repository.dispatchFindStaffScheduleSettings(Boolean.class, staffId);
        return (preferences.isEmpty() || preferences.getFirst()) && workflow.eligibility(staffId, booking, profile).isEmpty();
    }
}
