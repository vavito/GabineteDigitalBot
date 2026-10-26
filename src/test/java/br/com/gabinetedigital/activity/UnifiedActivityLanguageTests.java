package br.com.gabinetedigital.activity;

import br.com.gabinetedigital.ai.*;
import java.net.*;
import java.net.http.HttpClient;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

@EnabledIfSystemProperty(named="calendar.activity.live",matches="true")
class UnifiedActivityLanguageTests {
    ActivityTestHarness h;
    AssistantService assistant;
    @BeforeEach void setup() throws Exception {
        h=new ActivityTestHarness();var env=new Properties();try(var reader=Files.newBufferedReader(Path.of(".env"))){env.load(reader);}
        var key=env.getProperty("OPENAI_API_KEY","");assertThat(key.isBlank()).isFalse();
        assistant=h.assistant(new OpenAiLlmGateway(HttpClient.newHttpClient(),URI.create("https://api.openai.com/v1/responses"),
            new AiProperties("openai","gpt-6.1-sol","low",key,10,4096,120000,120),h.mapper));
    }
    @AfterEach void close(){h.close();}
    AssistantResult say(String text) {var result=assistant.respond(UUID.randomUUID(),h.conversationId,123,text);
        assertThat(result.status()).as(result.text()+" "+result.toolResults()).isEqualTo("COMPLETED");return result;}
    ScheduledActivity only(){assertThat(h.activities.list(null)).hasSize(1);return h.activities.list(null).getFirst();}
    @Test void explicitNoReminderCreatesAllDayEventWithoutAnyAlerts() {
        var reply=say("Preciso comprar uma tinta amanhã, não precisa me lembrar.");var a=only();
        assertThat(a.date()).isEqualTo(h.tomorrow());assertThat(a.startsAt()).isNull();assertThat(a.notifyEnabled()).isFalse();
        assertThat(h.calendar.events.get(a.calendarEventId()).metadata().reminderMinutes()).isEmpty();
        assertThat(reply.text()).contains("Sem avisos");verifyNoInteractions(h.approvals);
    }
    @Test void vagueTaskOffersRegistrationOnlyAndFollowupWorksWithoutHistory() {
        var first=say("Preciso comprar uma tinta amanhã.");
        assertThat(h.activities.list(null)).isEmpty();assertThat(h.calendar.actualCreates).isZero();
        assertThat(first.text().toLowerCase()).contains("hor");assertThat(first.text().toLowerCase()).containsAnyOf("sem aviso","só registrar","so registrar","apenas registrar");
        assertThat(h.intents.current(h.conversationId)).isPresent();h.omitHistory=true;
        say("Não precisa me avisar, só registra mesmo.");var a=only();
        assertThat(a.date()).isEqualTo(h.tomorrow());assertThat(a.title()).containsIgnoringCase("tinta");assertThat(a.notifyEnabled()).isFalse();
    }
    @Test void vagueTaskThenChosenTimeEnablesBothChannels() {
        say("Tenho que comprar tinta amanhã.");assertThat(h.activities.list(null)).isEmpty();
        say("Me lembra às 14h.");var a=only();assertThat(a.notifyEnabled()).isTrue();assertThat(a.minutesBefore()).isZero();
        assertThat(a.startsAt()).isEqualTo(h.tomorrow().atTime(14,0).atZone(ZoneId.of(a.timeZone())).toInstant());
        assertThat(h.calendar.events.get(a.calendarEventId()).metadata().reminderMinutes()).containsExactly(0);
    }
    @Test void appointmentGetsRequestedAntecedenceWithoutApproval() {
        var reply=say("Amanhã tenho consulta às 15h, me avisa 30 minutos antes.");var a=only();
        assertThat(a.startsAt()).isEqualTo(h.tomorrow().atTime(15,0).atZone(ZoneId.of(a.timeZone())).toInstant());
        assertThat(a.minutesBefore()).isEqualTo(30);assertThat(a.notifyEnabled()).isTrue();
        assertThat(a.noticeAt()).isEqualTo(h.tomorrow().atTime(14,30).atZone(ZoneId.of(a.timeZone())).toInstant());
        assertThat(reply.text()).doesNotContain("aprova");verifyNoInteractions(h.approvals);
    }
    @Test void oneMinuteReminderIsOneCalendarEventAndNoLegacyReminder() {
        Instant before=Instant.now();say("Me lembre de beber água daqui a um minuto.");var a=only();
        assertThat(a.notifyEnabled()).isTrue();assertThat(a.minutesBefore()).isZero();
        assertThat(a.startsAt()).isBetween(before.plusSeconds(50),Instant.now().plusSeconds(70));
        assertThat(h.calendar.actualCreates).isEqualTo(1);
        assertThat(h.jdbc.queryForObject("select count(*) from reminders",Integer.class)).isZero();
    }
    @Test void compoundRequestKeepsIndependentAlertChoices() {
        var reply=say("Amanhã às 15h tenho consulta, me avise 30 minutos antes. Também registre comprar tinta amanhã, mas dessa não precisa me lembrar.");
        assertThat(h.activities.list(null)).hasSize(2);
        assertThat(h.activities.list(null).stream().filter(ScheduledActivity::notifyEnabled).count()).isEqualTo(1);
        assertThat(h.activities.list(null).stream().filter(a->!a.notifyEnabled()).findFirst().orElseThrow().date()).isEqualTo(h.tomorrow());
        assertThat(reply.text()).contains("Sem avisos","Avisos no Telegram");
    }
    @Test void noReminderWithoutDateAsksOnlyForDateThenRecords() {
        say("Preciso comprar tinta. Só registra, sem me avisar.");assertThat(h.activities.list(null)).isEmpty();
        say("Amanhã.");var a=only();assertThat(a.notifyEnabled()).isFalse();assertThat(a.date()).isEqualTo(h.tomorrow());
    }
}
