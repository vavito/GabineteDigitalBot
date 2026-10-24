package br.com.gabinetedigital.integration.gmail;

import br.com.gabinetedigital.integration.IntegrationResult;
import br.com.gabinetedigital.integration.IntegrationStatus;
import java.util.List;
import java.util.Objects;

/** Adaptador fictício para desenvolvimento e avaliações; não é um bean da aplicação. */
public final class SimulatedGmailGateway implements GmailGateway {
    private final List<GmailMessage> messages;
    private final IntegrationStatus forcedStatus;

    public SimulatedGmailGateway(List<GmailMessage> messages) {
        this.messages = List.copyOf(Objects.requireNonNull(messages, "messages"));
        this.forcedStatus = IntegrationStatus.AVAILABLE;
    }

    private SimulatedGmailGateway(IntegrationStatus forcedStatus) {
        this.messages = List.of();
        this.forcedStatus = forcedStatus;
    }

    public static SimulatedGmailGateway disconnected() {
        return new SimulatedGmailGateway(IntegrationStatus.DISCONNECTED);
    }

    public static SimulatedGmailGateway failing() {
        return new SimulatedGmailGateway(IntegrationStatus.ERROR);
    }

    @Override
    public IntegrationResult<List<GmailMessage>> listRecentMessages(GmailQuery query) {
        Objects.requireNonNull(query, "query");
        if (forcedStatus == IntegrationStatus.DISCONNECTED)
            return IntegrationResult.disconnected("Simulação: Gmail desconectado.", true);
        if (forcedStatus == IntegrationStatus.ERROR)
            return IntegrationResult.error("Simulação: falha ao consultar Gmail.", true);
        List<GmailMessage> matching = messages.stream()
            .filter(message -> !message.receivedAt().isBefore(query.receivedAtOrAfter()))
            .filter(message -> message.receivedAt().isBefore(query.receivedBefore()))
            .sorted(java.util.Comparator.comparing(GmailMessage::receivedAt).reversed())
            .limit(query.maxResults())
            .toList();
        return IntegrationResult.available(matching, "Dados fictícios de e-mail; não correspondem à conta Google.", true);
    }
}
