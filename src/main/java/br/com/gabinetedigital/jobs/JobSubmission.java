package br.com.gabinetedigital.jobs;

import java.time.Instant;

public record JobSubmission(String type, String payload, Instant availableAt, int maxAttempts) {
    public JobSubmission(String type, String payload, int maxAttempts) {
        this(type, payload, null, maxAttempts);
    }
}
