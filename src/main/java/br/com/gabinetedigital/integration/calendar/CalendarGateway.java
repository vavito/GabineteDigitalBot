package br.com.gabinetedigital.integration.calendar;

import br.com.gabinetedigital.integration.IntegrationResult;
import java.util.List;

/** Porta somente de leitura. Escrita em agenda exige escopo e tarefa próprios. */
public interface CalendarGateway {
    IntegrationResult<List<CalendarEvent>> listEvents(CalendarQuery query);

    default IntegrationResult<CalendarEvent> createEvent(CreateCalendarEventCommand command) {
        return IntegrationResult.error("Criação de eventos não está disponível neste adaptador.");
    }
}
