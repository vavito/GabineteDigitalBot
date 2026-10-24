package br.com.gabinetedigital.ai;

import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/assistant/usage")
public class AiUsageController {
    private final AiUsageService usage;
    public AiUsageController(AiUsageService usage) { this.usage=usage; }
    @GetMapping public AiUsageReport currentMonth() { return usage.snapshot(); }
}
