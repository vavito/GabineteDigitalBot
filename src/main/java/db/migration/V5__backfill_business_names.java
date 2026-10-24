package db.migration;

import br.com.gabinetedigital.business.BusinessNames;
import org.flywaydb.core.api.migration.*;

/** Normalization v1 must remain stable for existing deployments. */
public class V5__backfill_business_names extends BaseJavaMigration {
    @Override public Integer getChecksum() { return 20261023; }
    @Override public void migrate(Context context) throws Exception {
        var connection=context.getConnection();
        try(var query=connection.prepareStatement("select id,name from businesses");
            var update=connection.prepareStatement("update businesses set normalized_name=? where id=?");
            var rows=query.executeQuery()) {
            while(rows.next()) {
                // Old names consisting only of punctuation remain searchable by UUID, never by an empty reference.
                update.setString(1,BusinessNames.normalize(rows.getString("name")));
                update.setObject(2,rows.getObject("id"));
                update.addBatch();
            }
            update.executeBatch();
        }
        try(var statement=connection.createStatement()) {
            statement.execute("alter table businesses alter column normalized_name set not null");
        }
    }
}
