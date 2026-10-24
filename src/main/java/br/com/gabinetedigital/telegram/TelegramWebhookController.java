package br.com.gabinetedigital.telegram;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
@RequestMapping("/api/telegram/webhook")
@ConditionalOnProperty(prefix = "app.telegram", name = "enabled", havingValue = "true")
public class TelegramWebhookController {
    private final TelegramWebhookService service;

    public TelegramWebhookController(TelegramWebhookService service) {
        this.service = service;
    }

    @PostMapping
    public ResponseEntity<TelegramIngressResult> receive(
        @RequestHeader(name = TelegramWebhookService.SECRET_HEADER, required = false) String secret,
        @RequestBody JsonNode update
    ) {
        try {
            return ResponseEntity.ok(service.accept(secret, update));
        } catch (TelegramWebhookAuthenticationException rejected) {
            return ResponseEntity.status(401).build();
        }
    }
}
