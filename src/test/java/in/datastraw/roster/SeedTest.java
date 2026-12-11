package in.datastraw.roster;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:roster-test;DB_CLOSE_DELAY=-1")
class SeedTest {
    @Autowired JdbcClient db;

    @Test
    void seedRepresentsTheAssessmentStaffingPatterns() {
        assertThat(db.sql("SELECT COUNT(*) FROM employee").query(Integer.class).single()).isEqualTo(30);
        assertThat(db.sql("SELECT COUNT(*) FROM brand").query(Integer.class).single()).isEqualTo(25);
        assertThat(db.sql("""
                SELECT COUNT(*) FROM (
                    SELECT w.brand_id FROM workstream w JOIN allocation a ON w.id=a.workstream_id
                    WHERE a.role='PRIMARY' GROUP BY w.brand_id HAVING COUNT(DISTINCT a.employee_id)=1
                )
                """).query(Integer.class).single()).isEqualTo(20);
    }
}
