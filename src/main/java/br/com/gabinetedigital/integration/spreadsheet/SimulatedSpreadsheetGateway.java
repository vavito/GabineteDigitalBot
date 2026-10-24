package br.com.gabinetedigital.integration.spreadsheet;

import br.com.gabinetedigital.integration.IntegrationResult;
import br.com.gabinetedigital.integration.IntegrationStatus;
import java.util.Map;
import java.util.Objects;

/** Adaptador fictício para desenvolvimento e avaliações; não é um bean da aplicação. */
public final class SimulatedSpreadsheetGateway implements SpreadsheetGateway {
    private final Map<String, SpreadsheetRange> rangesByKey;
    private final IntegrationStatus forcedStatus;

    public SimulatedSpreadsheetGateway(Map<String, SpreadsheetRange> rangesByKey) {
        this.rangesByKey = Map.copyOf(Objects.requireNonNull(rangesByKey, "rangesByKey"));
        this.forcedStatus = IntegrationStatus.AVAILABLE;
    }

    private SimulatedSpreadsheetGateway(IntegrationStatus forcedStatus) {
        this.rangesByKey = Map.of();
        this.forcedStatus = forcedStatus;
    }

    public static SimulatedSpreadsheetGateway disconnected() {
        return new SimulatedSpreadsheetGateway(IntegrationStatus.DISCONNECTED);
    }

    public static SimulatedSpreadsheetGateway failing() {
        return new SimulatedSpreadsheetGateway(IntegrationStatus.ERROR);
    }

    @Override
    public IntegrationResult<SpreadsheetRange> readRange(SpreadsheetRangeQuery query) {
        Objects.requireNonNull(query, "query");
        if (forcedStatus == IntegrationStatus.DISCONNECTED)
            return IntegrationResult.disconnected("Simulação: planilha desconectada.", true);
        if (forcedStatus == IntegrationStatus.ERROR)
            return IntegrationResult.error("Simulação: falha ao consultar planilha.", true);
        SpreadsheetRange range = rangesByKey.get(key(query.spreadsheetId(), query.a1Range()));
        if (range == null) return IntegrationResult.disconnected("Intervalo fictício não configurado.", true);
        return IntegrationResult.available(range, "Dados fictícios de planilha; não correspondem aos arquivos do cliente.", true);
    }

    public static String key(String spreadsheetId, String a1Range) {
        return spreadsheetId + "!" + a1Range;
    }
}
