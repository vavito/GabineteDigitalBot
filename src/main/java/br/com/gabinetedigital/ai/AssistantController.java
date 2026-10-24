package br.com.gabinetedigital.ai;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/assistant/messages")
public class AssistantController {
    public record Message(@NotNull UUID requestId,UUID conversationId,@NotBlank @Size(max=8000) String text) {}
    private final AssistantService service;
    public AssistantController(AssistantService service) { this.service=service; }
    @PostMapping
    public ResponseEntity<AssistantResult> respond(@Valid @RequestBody Message message) {
        var result=service.respond(message.requestId(),message.conversationId(),message.text());
        return ResponseEntity.status(result.status().equals("FAILED")?502:200).body(result);
    }
}
