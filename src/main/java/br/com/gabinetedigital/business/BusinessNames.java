package br.com.gabinetedigital.business;

import java.text.Normalizer;
import java.util.Locale;

/** Stable v1 normalization shared with migration V5: do not change without a new data migration. */
public final class BusinessNames {
    private BusinessNames() {}
    public static String normalize(String value) {
        return Normalizer.normalize(value,Normalizer.Form.NFD).replaceAll("\\p{M}+","")
            .toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+"," ").strip();
    }
    public static String requireName(String value) {
        if (value==null || value.length()>120) throw new IllegalArgumentException("Nome deve ter ate 120 caracteres.");
        var normalized=normalize(value);
        if (normalized.isBlank() || normalized.length()>240)
            throw new IllegalArgumentException("Nome deve conter letras ou numeros.");
        return normalized;
    }
}
