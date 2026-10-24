package br.com.gabinetedigital.reminder;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import java.util.List;
import java.util.UUID;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/reminders")
public class ReminderController {
    private final ReminderService service;

    public ReminderController(ReminderService service) {
        this.service = service;
    }

    @PostMapping
    public ReminderRecord create(@Valid @RequestBody CreateReminder request) {
        return service.create(request);
    }

    @GetMapping
    public List<ReminderRecord> list(
        @RequestParam(defaultValue = "SCHEDULED") ReminderStatus status,
        @RequestParam(defaultValue = "0") @Min(0) int page
    ) {
        return service.list(status, page);
    }

    @GetMapping("/{id}")
    public ReminderRecord find(@PathVariable UUID id) {
        return service.find(id).orElseThrow(() -> new java.util.NoSuchElementException("Lembrete nao encontrado."));
    }

    @PatchMapping("/{id}/cancel")
    public ReminderRecord cancel(@PathVariable UUID id) {
        return service.cancel(id);
    }
}
