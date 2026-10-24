package br.com.gabinetedigital.integration.gmail;

import br.com.gabinetedigital.integration.IntegrationResult;
import java.util.List;

/** Porta somente de leitura; mensagens não são enviadas ou alteradas por esta interface. */
public interface GmailGateway {
    IntegrationResult<List<GmailMessage>> listRecentMessages(GmailQuery query);
}
