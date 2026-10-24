package br.com.gabinetedigital.integration.spreadsheet;

import br.com.gabinetedigital.integration.IntegrationResult;

/** Porta somente de leitura. Escritas aguardam mapeamento de origem, deduplicação e autorização. */
public interface SpreadsheetGateway {
    IntegrationResult<SpreadsheetRange> readRange(SpreadsheetRangeQuery query);
}
