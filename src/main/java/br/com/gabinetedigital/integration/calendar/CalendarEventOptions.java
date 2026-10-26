package br.com.gabinetedigital.integration.calendar;

/** Explicit per-user native alerts; disabled means no inherited Calendar defaults. */
public record CalendarEventOptions(boolean notifyEnabled, Integer minutesBefore, boolean transparent, String activityId) {
    public CalendarEventOptions {
        if(notifyEnabled && (minutesBefore==null || minutesBefore<0 || minutesBefore>10080))
            throw new IllegalArgumentException("Antecedência do aviso inválida.");
        if(!notifyEnabled && minutesBefore!=null) throw new IllegalArgumentException("Atividade sem aviso não tem antecedência.");
        if(activityId!=null) java.util.UUID.fromString(activityId);
    }
}
