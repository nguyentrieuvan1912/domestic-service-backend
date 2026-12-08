package com.domesticservice.ai.controller;

import com.domesticservice.ai.service.AdminAssistant;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/ai-assistant/admin/conversations")
public class AdminAssistantController {
    private final AdminAssistant assistant;

    public AdminAssistantController(AdminAssistant assistant) { this.assistant = assistant; }

    @GetMapping
    List<Map<String, Object>> list(@RequestHeader(value="Authorization", required=false) String token) {
        return assistant.list(token);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    Map<String, Object> create(@RequestHeader(value="Authorization", required=false) String token) {
        return assistant.create(token);
    }

    @GetMapping("/{id}/messages")
    List<Map<String, Object>> messages(@RequestHeader(value="Authorization", required=false) String token, @PathVariable long id) {
        return assistant.messages(token, id);
    }

    @PostMapping("/{id}/messages")
    Map<String, Object> send(@RequestHeader(value="Authorization", required=false) String token,
                             @PathVariable long id, @RequestBody AdminAssistant.Question question) {
        return assistant.send(token, id, question);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void clear(@RequestHeader(value="Authorization", required=false) String token, @PathVariable long id) {
        assistant.clear(token, id);
    }
}
