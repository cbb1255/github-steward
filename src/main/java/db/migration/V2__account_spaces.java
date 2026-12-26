package db.migration;

import java.sql.Connection;
import java.sql.SQLException;
import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

public class V2__account_spaces extends BaseJavaMigration {
    @Override
    public void migrate(Context context) throws SQLException {
        Connection db = context.getConnection();
        try (var sql = db.createStatement()) {
            sql.execute("""
                    CREATE TABLE steward_accounts (
                        id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
                        username VARCHAR(48) NOT NULL UNIQUE, salt VARCHAR(64) NOT NULL,
                        password_hash VARCHAR(128) NOT NULL, enabled BOOLEAN NOT NULL DEFAULT TRUE
                    )
                    """);
            sql.execute("""
                    CREATE TABLE steward_sessions (
                        digest CHAR(64) NOT NULL PRIMARY KEY,
                        account_id BIGINT NOT NULL REFERENCES steward_accounts(id),
                        expires_at TIMESTAMP(6) NOT NULL
                    )
                    """);
            // Existing repositories remain in the offline workspace (owner 0).
            sql.execute("ALTER TABLE repositories ADD COLUMN owner_id BIGINT NOT NULL DEFAULT 0");
            sql.execute("CREATE UNIQUE INDEX uk_owner_repo ON repositories(owner_id,github_repo_id)");
            if (db.getMetaData().getDatabaseProductName().equals("H2")) {
                String constraint;
                try (var row = sql.executeQuery("""
                        SELECT constraint_name FROM information_schema.table_constraints
                        WHERE LOWER(table_name)='repositories' AND constraint_type='UNIQUE'
                        """)) {
                    if (!row.next()) throw new SQLException("Missing V1 repository constraint");
                    constraint = row.getString(1);
                }
                sql.execute("ALTER TABLE repositories DROP CONSTRAINT " + sql.enquoteIdentifier(constraint, true));
            } else {
                sql.execute("ALTER TABLE repositories DROP INDEX github_repo_id");
            }
            sql.execute("""
                    CREATE TABLE repository_watch (
                        repository_id BIGINT NOT NULL PRIMARY KEY, seen_sha VARCHAR(64) NOT NULL,
                        observed_sha VARCHAR(64) NOT NULL,
                        FOREIGN KEY (repository_id) REFERENCES repositories(id) ON DELETE CASCADE
                    )
                    """);
        }
    }
}
