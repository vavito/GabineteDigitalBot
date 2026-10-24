package br.com.gabinetedigital.integration.spreadsheet;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** Valores tipados retornados pelo Sheets API; os campos e regras financeiras ainda serão mapeados. */
public record SpreadsheetRange(String spreadsheetId, String a1Range, List<List<Object>> values) {
    public SpreadsheetRange {
        if (spreadsheetId == null || spreadsheetId.isBlank()) throw new IllegalArgumentException("ID da planilha obrigatório.");
        if (a1Range == null || a1Range.isBlank()) throw new IllegalArgumentException("Intervalo A1 obrigatório.");
        Objects.requireNonNull(values, "values");
        List<List<Object>> copy = new ArrayList<>(values.size());
        for (List<Object> row : values) {
            List<Object> rowCopy = new ArrayList<>(Objects.requireNonNull(row, "row").size());
            for (Object value : row) {
                if (value != null && !(value instanceof String || value instanceof Number || value instanceof Boolean))
                    throw new IllegalArgumentException("Valor de célula precisa ser texto, número ou booleano.");
                rowCopy.add(value);
            }
            copy.add(Collections.unmodifiableList(rowCopy));
        }
        values = List.copyOf(copy);
    }
}
