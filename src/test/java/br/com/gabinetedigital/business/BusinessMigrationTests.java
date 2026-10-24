package br.com.gabinetedigital.business;

import java.sql.DriverManager;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import static org.assertj.core.api.Assertions.*;

class BusinessMigrationTests {
    @Test void backfillsExistingNamesWithoutChangingIdentifiersOrDisplayNames() throws Exception {
        var url="jdbc:h2:mem:business_upgrade_"+UUID.randomUUID()+";MODE=PostgreSQL;DB_CLOSE_DELAY=-1";
        try(var connection=DriverManager.getConnection(url,"sa","");var statement=connection.createStatement()) {
            var source=new SingleConnectionDataSource(connection,true);
            Flyway.configure().dataSource(source).target("3").load().migrate();
            var id=UUID.randomUUID();
            try(var insert=connection.prepareStatement("insert into businesses(id,version,name,financial_context) values (?,0,?,'BUSINESS')")) {
                insert.setObject(1,id);insert.setString(2,"Obra São José");insert.executeUpdate();
            }
            Flyway.configure().dataSource(source).load().migrate();
            try(var rows=statement.executeQuery("select id,name,normalized_name from businesses")) {
                assertThat(rows.next()).isTrue();
                assertThat(rows.getObject(1,UUID.class)).isEqualTo(id);
                assertThat(rows.getString(2)).isEqualTo("Obra São José");
                assertThat(rows.getString(3)).isEqualTo("obra sao jose");
            }
        }
    }
}
