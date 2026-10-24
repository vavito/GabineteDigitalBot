package br.com.gabinetedigital.integration.spreadsheet;

/** Leitura de um intervalo A1 em uma planilha identificada por ID; não permite escrita. */
public record SpreadsheetRangeQuery(String spreadsheetId, String a1Range) {
    public SpreadsheetRangeQuery {
        if (spreadsheetId == null || spreadsheetId.isBlank())
            throw new IllegalArgumentException("ID da planilha obrigatório.");
        if (a1Range == null || a1Range.isBlank()) throw new IllegalArgumentException("Intervalo A1 obrigatório.");
        if (spreadsheetId.length() > 200 || a1Range.length() > 500)
            throw new IllegalArgumentException("ID ou intervalo da planilha excede o limite.");
    }
}
