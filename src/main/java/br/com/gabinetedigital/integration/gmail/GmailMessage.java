package br.com.gabinetedigital.integration.gmail;

import java.time.Instant;

/** Metadados e trecho curto; não contém corpo completo, anexos nem ação de envio. */
public record GmailMessage(String id, String threadId, String sender, String subject, Instant receivedAt, String snippet) {
    public GmailMessage {
        if (id == null || id.isBlank()) throw new IllegalArgumentException("ID externo da mensagem obrigatório.");
        if (threadId == null || threadId.isBlank()) throw new IllegalArgumentException("ID da conversa obrigatório.");
        if (sender == null || sender.isBlank()) throw new IllegalArgumentException("Remetente obrigatório.");
        if (subject == null) subject = "(sem assunto)";
        if (receivedAt == null) throw new IllegalArgumentException("Data de recebimento obrigatória.");
        if (snippet == null) snippet = "";
        if (snippet.length() > 1000) snippet = snippet.substring(0, 1000);
    }
}
