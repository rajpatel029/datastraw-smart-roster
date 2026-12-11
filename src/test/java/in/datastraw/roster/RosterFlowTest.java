package in.datastraw.roster;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "spring.datasource.url=jdbc:h2:mem:roster-flow;DB_CLOSE_DELAY=-1")
class RosterFlowTest {
    private static final YearMonth DECEMBER = YearMonth.of(2026, 12);
    private final HttpClient http = HttpClient.newHttpClient();
    @LocalServerPort int port;
    @Autowired RosterService roster;

    @Test
    void managerCanGenerateApproveLeaveResolveGapsAndValidateOverlap() throws Exception {
        assertThat(get("/")).contains("Generate a roster to see coverage");
        post("/generate", "month=2026-12");
        var initial = dailyCoverage(8);
        assertThat(initial.get(0).status()).isEqualTo("Covered");
        assertThat(initial.get(1).status()).isEqualTo("Covered");
        assertThat(dailyCoverage(25).get(0).status()).isEqualTo("Closed");
        assertThat(dailyCoverage(25).get(8).required()).isEqualTo(1);
        assertThat(dailyCoverage(13).get(40).status()).isEqualTo("Understaffed");

        post("/absence", "employee=1&day=2026-12-08&kind=LEAVE&status=APPROVED&demo=true");
        assertThat(dailyCoverage(8).subList(0, 2)).allMatch(c -> c.status().equals("Uncovered"));
        assertThat(get("/?month=2026-12&view=brand&id=1")).contains("Approved leave", "Backup available", "Uncovered");
        post("/shift", "day=2026-12-08&workstream=1&employee=2&action=ASSIGN");
        post("/shift", "day=2026-12-08&workstream=2&employee=2&action=ASSIGN");
        assertThat(dailyCoverage(8).subList(0, 2)).allMatch(c -> c.status().equals("Covered"));

        post("/allocation", "month=2026-12&workstream=9&employee=2&role=BACKUP");
        post("/shift", "day=2026-12-08&workstream=9&employee=2&action=ASSIGN");
        assertThat(dailyCoverage(8).get(0).status()).isEqualTo("Uncovered");
        assertThat(dailyCoverage(8).get(8).shifts()).anyMatch(s -> s.reason().contains("Overlaps Juniper Home"));
        post("/shift", "day=2026-12-08&workstream=9&employee=2&action=RESET");
        assertThat(dailyCoverage(8).get(0).status()).isEqualTo("Covered");

        assertThat(get("/?view=company")).contains("Juniper Home", "Employee schedules");
        assertThat(get("/?view=pod&id=1")).contains("North / Asha Rao");
        assertThat(get("/?view=process&id=1")).contains("Customer Support");
        assertThat(get("/?view=employee&id=1")).contains("Asha Rao", "Approved leave");
        assertThat(get("/settings")).contains("Client operating rules", "Resource allocations");

        post("/rule", "month=2026-12&workstream=1&operatingRule=NO_SUNDAY_HOLIDAY&starts=09%3A00&ends=13%3A00&minimum=2");
        assertThat(dailyCoverage(8).get(0).status()).isEqualTo("Understaffed");
        post("/availability", "month=2026-12&employee=2&weeklyOff=2&offType=FIXED");
        assertThat(dailyCoverage(8).get(0).shifts()).anyMatch(s -> s.reason().contains("Weekly off"));
        post("/holiday", "month=2026-12&day=2026-12-08&name=Practice+holiday&action=SAVE");
        assertThat(dailyCoverage(8).get(0).status()).isEqualTo("Closed");
        assertThat(dailyCoverage(8).get(0).hasIssue()).isTrue();
    }

    private List<RosterService.Coverage> dailyCoverage(int day) {
        LocalDate date = DECEMBER.atDay(day);
        return roster.plan(DECEMBER, true).days().stream().filter(d -> d.date().equals(date)).findFirst().orElseThrow().coverage();
    }

    private String get(String path) throws Exception {
        var response = http.send(HttpRequest.newBuilder(uri(path)).GET().build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(path + " / " + response.body()).isEqualTo(200);
        return response.body();
    }

    private void post(String path, String fields) throws Exception {
        var request = HttpRequest.newBuilder(uri(path)).header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(fields)).build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as(path + " / " + response.body()).isEqualTo(302);
    }

    private URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }
}
