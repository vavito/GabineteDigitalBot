package br.com.gabinetedigital.conversation;

import java.sql.DriverManager;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import static org.assertj.core.api.Assertions.*;

class ConversationMigrationTests {
    @Test void upgradePreservesOldResultsWithoutInventingMessages() throws Exception {
        var url="jdbc:h2:mem:upgrade_"+UUID.randomUUID()+";MODE=PostgreSQL;DB_CLOSE_DELAY=-1";
        var id=UUID.randomUUID();
        try(var connection=DriverManager.getConnection(url,"sa","");var statement=connection.createStatement()) {
            // Keep the migration connection alive: H2 2.4 caches IN-check comparisons against its session.
            var source=new SingleConnectionDataSource(connection,true);
            Flyway.configure().dataSource(source).target("2").load().migrate();
            try(var insert=connection.prepareStatement("insert into assistant_requests(id,version,message_hash,status,created_at,result_json) values (?,0,?,'COMPLETED',current_timestamp,?)")) {
                insert.setObject(1,id); insert.setString(2,"a".repeat(64)); insert.setString(3,"{\"legacy\":true}"); insert.executeUpdate();
            }
            Flyway.configure().dataSource(source).load().migrate();
            try(var rows=statement.executeQuery("select conversation_id,turn_index,result_json from assistant_requests")) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getObject(1,UUID.class)).isEqualTo(id);
                assertThat(rows.getLong(2)).isEqualTo(1);
                assertThat(rows.getString(3)).isEqualTo("{\"legacy\":true}");
            }
            try(var rows=statement.executeQuery("select count(*) from conversation_messages")) {
                rows.next(); assertThat(rows.getInt(1)).isZero();
            }
        }
    }
}
