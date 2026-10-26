package br.com.gabinetedigital.integration.calendar;

import java.util.List;

public record CalendarEventMetadata(boolean useDefaultReminders, List<Integer> reminderMinutes, String activityId) {
    public CalendarEventMetadata { reminderMinutes=List.copyOf(reminderMinutes); }
}
