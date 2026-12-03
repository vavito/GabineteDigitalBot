package br.com.gabinetedigital.summary;

import java.time.Instant;

/** A single normalized item supplied to the summary formatter. */
public record SummaryItem(String id, String title, String detail, Instant relevantAt, String link) {
    public SummaryItem(String id, String title, String detail, Instant relevantAt) {
        this(id, title, detail, relevantAt, null);
    }

    public SummaryItem {
        if (id == null || id.isBlank()) throw new IllegalArgumentException("Identificador do item obrigatorio.");
        if (title == null || title.isBlank()) throw new IllegalArgumentException("Titulo do item obrigatorio.");
        if (detail == null) detail = "";
    }
}
