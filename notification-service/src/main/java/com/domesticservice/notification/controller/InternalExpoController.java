package com.domesticservice.notification.controller;

import com.domesticservice.notification.service.ExpoTransport;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/internal/expo")
public class InternalExpoController {
    private final ExpoTransport transport;
    private final byte[] serviceKey;

    public InternalExpoController(ExpoTransport transport, @Value("${INTERNAL_SERVICE_TOKEN:}") String serviceKey) {
        this.transport = transport;
        this.serviceKey = serviceKey.getBytes(StandardCharsets.UTF_8);
    }

    @PostMapping("/{delivery}/attempts/{attempt}")
    public ResponseEntity<?> send(@RequestHeader(value = "X-Service-Key", defaultValue = "") String key,
                                  @PathVariable long delivery, @PathVariable int attempt,
                                  @RequestBody Map<String, Object> message) {
        authenticate(key, delivery);
        if (attempt < 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        return transport.send(delivery, attempt, message);
    }

    @PostMapping("/{delivery}/receipt")
    public ResponseEntity<?> receipt(@RequestHeader(value = "X-Service-Key", defaultValue = "") String key,
                                     @PathVariable long delivery, @RequestBody Map<String, String> body)
        throws IOException, InterruptedException {
        authenticate(key, delivery);
        String ticket = body.get("ticket");
        if (ticket == null || ticket.isBlank() || ticket.length() > 200) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        return transport.receipt(delivery, ticket);
    }

    private void authenticate(String supplied, long delivery) {
        if (serviceKey.length == 0 || !MessageDigest.isEqual(serviceKey, supplied.getBytes(StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        if (delivery <= 0) throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
    }
}
