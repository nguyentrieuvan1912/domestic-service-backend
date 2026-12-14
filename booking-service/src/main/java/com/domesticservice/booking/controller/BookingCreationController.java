package com.domesticservice.booking.controller;

import com.domesticservice.booking.service.BookingCreationService;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/booking")
public class BookingCreationController {

    private final BookingCreationService service;

    public BookingCreationController(BookingCreationService service) {
        this.service = service;
    }

    @PostMapping("/bookings")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> create(@RequestHeader(value = "Authorization", required = false) String token, @RequestBody Map<String, Object> b) {
        return service.create(token, b);
    }

    @PostMapping("/bookings/{sourceId}/rebook-preview")
    public Map<String, Object> rebookPreview(@RequestHeader(value = "Authorization", required = false) String token,
                                             @PathVariable long sourceId, @RequestBody Map<String, Object> body) {
        return service.rebookPreview(token, sourceId, body);
    }

    @PostMapping("/bookings/{sourceId}/rebook")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> rebook(@RequestHeader(value = "Authorization", required = false) String token,
                                      @PathVariable long sourceId, @RequestBody Map<String, Object> body) {
        return service.rebook(token, sourceId, body);
    }

    @GetMapping("/customer/staff")
    public List<Map<String, Object>> search(@RequestHeader(value = "Authorization", required = false) String token, @RequestParam(required = false) Long serviceId, @RequestParam long addressId, @RequestParam String startsAt, @RequestParam(defaultValue = "60") int durationMinutes) {
        return service.staffSearch(token, serviceId, addressId, startsAt, durationMinutes);
    }
}
