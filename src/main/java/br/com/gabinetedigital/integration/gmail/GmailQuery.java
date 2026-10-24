package br.com.gabinetedigital.integration.gmail;

import java.time.Instant;
import java.util.Objects;

/** Consulta limitada por período e quantidade; critérios de relevância serão refinados com o cliente. */
public record GmailQuery(Instant receivedAtOrAfter, Instant receivedBefore, int maxResults) {
    public GmailQuery {
        Objects.requireNonNull(receivedAtOrAfter, "receivedAtOrAfter");
        Objects.requireNonNull(receivedBefore, "receivedBefore");
        if (!receivedBefore.isAfter(receivedAtOrAfter))
            throw new IllegalArgumentException("O fim da consulta precisa ser posterior ao início.");
        if (maxResults < 1 || maxResults > 100)
            throw new IllegalArgumentException("A quantidade deve ficar entre 1 e 100 mensagens.");
    }
}
