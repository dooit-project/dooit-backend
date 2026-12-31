package pj.dooit.goal;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.init.ScriptUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;

import static org.assertj.core.api.Assertions.assertThat;

class GoalPlanSchemaTest {
    @Test
    void freshSchemaAllowsPlansAndOccurrencesWithoutAMinimumAction() throws SQLException, IOException {
        // H2 supports the initial table definitions but not MySQL's multi-action ALTER statements.
        String schema = new ClassPathResource("schema.sql").getContentAsString(StandardCharsets.UTF_8);
        String definitions = schema.split("(?im)^ALTER TABLE ", 2)[0];
        try (Connection db = DriverManager.getConnection("jdbc:h2:mem:;MODE=MySQL")) {
            ByteArrayResource script = new ByteArrayResource(definitions.getBytes(StandardCharsets.UTF_8));
            ScriptUtils.executeSqlScript(db, script);
            assertOptional(db, "GOAL_PLAN_VERSION", "MINIMUM_ACTION_TEXT");
            assertOptional(db, "GOAL_PLAN_OCCURRENCE", "SNAPSHOT_MINIMUM_ACTION_TEXT");
        }
    }

    private void assertOptional(Connection db, String table, String column) throws SQLException {
        try (ResultSet columns = db.getMetaData().getColumns(null, "PUBLIC", table, column)) {
            assertThat(columns.next()).as("%s.%s exists", table, column).isTrue();
            assertThat(columns.getInt("NULLABLE")).as("%s.%s", table, column)
                    .isEqualTo(DatabaseMetaData.columnNullable);
        }
    }
}
