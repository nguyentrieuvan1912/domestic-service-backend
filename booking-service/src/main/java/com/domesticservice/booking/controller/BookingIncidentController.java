package com.domesticservice.booking.controller;

import java.util.*;
import org.springframework.web.bind.annotation.*;
import com.domesticservice.booking.service.BookingIncidentService;

@RestController
@RequestMapping("/api/v1/booking")
public class BookingIncidentController {

    private final BookingIncidentService service;

    public BookingIncidentController(BookingIncidentService service) {
        this.service = service;
    }

    @GetMapping("/admin/incidents")
    public List<Map<String, Object>> list(@RequestHeader(value = "Authorization", required = false) String token) {
        return service.list(token);
    }

    @GetMapping("/admin/incidents/{id}/customer-messages")
    public Map<String, Object> adminConversation(@RequestHeader(value = "Authorization", required = false) String token,
                                                 @PathVariable long id) {
        return service.conversation(token, id, "ADMIN");
    }

    @PostMapping("/admin/incidents/{id}/customer-messages")
    public Map<String, Object> sendCustomerMessage(@RequestHeader(value = "Authorization", required = false) String token,
                                                   @PathVariable long id, @RequestBody Map<String, Object> body) {
        return service.sendMessage(token, id, body, "ADMIN");
    }

    @PatchMapping("/admin/incidents/{id}/customer-messages")
    public Map<String, Object> setRepliesClosed(@RequestHeader(value = "Authorization", required = false) String token,
                                               @PathVariable long id, @RequestBody Map<String, Object> body) {
        return service.setRepliesClosed(token, id, body.get("customerReplyClosed"));
    }

    @GetMapping("/bookings/{bookingId}/incident-conversations")
    public List<Map<String, Object>> customerConversations(@RequestHeader(value = "Authorization", required = false) String token,
                                                           @PathVariable long bookingId) {
        return service.customerConversations(token, bookingId);
    }

    @GetMapping("/incidents/{id}/messages")
    public Map<String, Object> customerConversation(@RequestHeader(value = "Authorization", required = false) String token,
                                                    @PathVariable long id) {
        return service.conversation(token, id, "CUSTOMER");
    }

    @PostMapping("/incidents/{id}/messages")
    public Map<String, Object> sendReply(@RequestHeader(value = "Authorization", required = false) String token,
                                         @PathVariable long id, @RequestBody Map<String, Object> body) {
        return service.sendMessage(token, id, body, "CUSTOMER");
    }

    @PatchMapping("/admin/incidents/{id}")
    public Map<String, Object> save(@RequestHeader(value = "Authorization", required = false) String token, @PathVariable long id, @RequestBody Map<String, Object> b) {
        return service.save(token, id, b);
    }
}
