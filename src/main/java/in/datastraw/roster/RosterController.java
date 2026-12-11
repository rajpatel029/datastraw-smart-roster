package in.datastraw.roster;

import java.time.*;
import java.time.format.DateTimeParseException;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@Controller
public class RosterController {
    private static final YearMonth DEMO_MONTH = YearMonth.of(2026, 12);
    private static final LocalDate DEMO_DAY = DEMO_MONTH.atDay(8);
    private final RosterService roster;
    private final JdbcClient db;

    public RosterController(RosterService roster, JdbcClient db) {
        this.roster = roster;
        this.db = db;
    }

    public record CalendarDay(LocalDate date, String holiday, long issues, long open) {}
    public record EmployeeDay(LocalDate date, String status, List<String> duties) {}

    @GetMapping("/")
    public String index(@RequestParam(defaultValue = "2026-12") String month,
                        @RequestParam(defaultValue = "company") String view,
                        @RequestParam(defaultValue = "0") int id,
                        @RequestParam(required = false) LocalDate day,
                        @RequestParam(defaultValue = "false") boolean issues,
                        Model model) {
        YearMonth selected = parseMonth(month);
        LocalDate date = day == null ? (selected.equals(DEMO_MONTH) ? DEMO_DAY : selected.atDay(1)) : day;
        require(YearMonth.from(date).equals(selected), "Choose a day in the selected month.");
        boolean generated = roster.generated(selected);
        var plan = roster.plan(selected, generated);
        var choices = switch (view) {
            case "company" -> List.<RosterService.Label>of();
            case "pod" -> roster.pods();
            case "brand" -> roster.brands();
            case "process" -> roster.processes();
            case "employee" -> plan.employees().stream().map(e -> new RosterService.Label(e.id(), e.name())).toList();
            default -> throw bad("Unknown roster view.");
        };
        int entity = id == 0 && !choices.isEmpty() ? choices.getFirst().id() : id;
        require(choices.isEmpty() || choices.stream().anyMatch(c -> c.id() == entity), "Unknown roster item.");
        var people = plan.employees().stream().filter(e -> switch (view) {
            case "pod" -> e.podId() == entity;
            case "employee" -> e.id() == entity;
            default -> true;
        }).toList();
        var personIds = people.stream().map(RosterService.Employee::id).toList();
        var visibleWork = plan.work().stream().filter(w -> switch (view) {
            case "brand" -> w.brandId() == entity;
            case "process" -> w.processId() == entity;
            case "pod", "employee" -> plan.allocations().stream()
                    .anyMatch(a -> a.workstreamId() == w.id() && personIds.contains(a.employeeId()))
                    || plan.edits().stream().anyMatch(e -> e.workstreamId() == w.id() && personIds.contains(e.employeeId()));
            default -> true;
        }).toList();
        var workIds = visibleWork.stream().map(RosterService.Work::id).toList();
        var calendar = plan.days().stream().map(d -> new CalendarDay(d.date(), d.holiday(),
                d.coverage().stream().filter(c -> workIds.contains(c.work().id()) && c.hasIssue()).count(),
                d.coverage().stream().filter(c -> workIds.contains(c.work().id()) && c.required() > 0).count())).toList();
        var selectedDay = plan.days().stream().filter(d -> d.date().equals(date)).findFirst().orElse(null);
        var coverage = selectedDay == null ? List.of() : selectedDay.coverage().stream()
                .filter(c -> workIds.contains(c.work().id()) && (!issues || c.hasIssue())).toList();
        var employeeDays = view.equals("employee")
                ? plan.days().stream().map(d -> employeeDay(d, entity)).toList() : List.of();

        model.addAttribute("month", selected);
        model.addAttribute("generated", generated);
        model.addAttribute("view", view);
        model.addAttribute("choices", choices);
        model.addAttribute("entity", entity);
        model.addAttribute("date", date);
        model.addAttribute("issues", issues);
        model.addAttribute("calendar", calendar);
        model.addAttribute("day", selectedDay);
        model.addAttribute("coverage", coverage);
        model.addAttribute("people", people);
        var employeeStatuses = new HashMap<Integer, String>();
        if (selectedDay != null) {
            people.forEach(e -> employeeStatuses.put(e.id(), employeeDay(selectedDay, e.id()).status()));
        }
        model.addAttribute("employeeStatuses", employeeStatuses);
        model.addAttribute("employeeDays", employeeDays);
        model.addAttribute("demo", selected.equals(DEMO_MONTH));
        model.addAttribute("demoLeave", plan.absences().stream()
                .filter(a -> a.workDay().equals(DEMO_DAY) && a.employeeId() == 1 && a.kind().equals("LEAVE"))
                .findFirst().orElse(null));
        return "roster";
    }

    private EmployeeDay employeeDay(RosterService.Day day, int employee) {
        var duties = new ArrayList<String>();
        boolean working = false;
        for (var coverage : day.coverage()) {
            for (var shift : coverage.shifts()) {
                if (shift.employeeId() != employee) continue;
                var work = coverage.work();
                duties.add(work.title() + " " + work.starts() + "–" + work.ends()
                        + (shift.valid() ? "" : " · " + shift.reason()));
                working |= shift.valid();
            }
        }
        String availability = day.availability().get(employee);
        String status = working ? (availability.equals("Preferred off") ? "Working · preferred off" : "Working")
                : (availability.equals("Available") ? "Available · no shift" : availability);
        return new EmployeeDay(day.date(), status, duties);
    }

    @GetMapping("/settings")
    public String settings(@RequestParam(defaultValue = "2026-12") String month, Model model) {
        YearMonth selected = parseMonth(month);
        var plan = roster.plan(selected, false);
        model.addAttribute("month", selected);
        model.addAttribute("plan", plan);
        var people = new HashMap<Integer, String>();
        plan.employees().forEach(e -> people.put(e.id(), e.name()));
        var work = new HashMap<Integer, String>();
        plan.work().forEach(w -> work.put(w.id(), w.title()));
        model.addAttribute("employeeNames", people);
        model.addAttribute("workNames", work);
        return "settings";
    }

    @PostMapping("/generate")
    public String generate(@RequestParam String month) {
        var selected = parseMonth(month);
        db.sql("MERGE INTO roster_month KEY(month_start) VALUES (?)").param(selected.atDay(1)).update();
        return "redirect:/?month=" + selected;
    }

    @PostMapping("/shift")
    public String shift(@RequestParam LocalDate day, @RequestParam int workstream,
                        @RequestParam int employee, @RequestParam String action,
                        @RequestParam(defaultValue = "company") String view,
                        @RequestParam(defaultValue = "0") int id) {
        require(roster.generated(YearMonth.from(day)), "Generate this month first.");
        require(Set.of("company", "pod", "brand", "process", "employee").contains(view), "Unknown view.");
        if (action.equals("RESET")) {
            db.sql("DELETE FROM schedule_edit WHERE work_day=? AND workstream_id=? AND employee_id=?")
                    .params(day, workstream, employee).update();
        } else {
            require(Set.of("ASSIGN", "EXCLUDE").contains(action), "Unknown schedule action.");
            require(exists("SELECT COUNT(*) FROM allocation WHERE workstream_id=? AND employee_id=?", workstream, employee),
                    "Add a resource allocation before editing this shift.");
            db.sql("MERGE INTO schedule_edit KEY(work_day, workstream_id, employee_id) VALUES (?, ?, ?, ?)")
                    .params(day, workstream, employee, action).update();
        }
        return "redirect:/?month=" + YearMonth.from(day) + "&day=" + day + "&view=" + view + "&id=" + id;
    }

    @PostMapping("/allocation")
    public String allocation(@RequestParam String month, @RequestParam int workstream,
                             @RequestParam int employee, @RequestParam String role) {
        YearMonth selected = parseMonth(month);
        verifyEmployee(employee);
        require(exists("SELECT COUNT(*) FROM workstream WHERE id=?", workstream), "Unknown brand process.");
        if (role.equals("REMOVE")) {
            db.sql("DELETE FROM allocation WHERE workstream_id=? AND employee_id=?").params(workstream, employee).update();
        } else {
            require(Set.of("PRIMARY", "BACKUP").contains(role), "Unknown allocation role.");
            db.sql("MERGE INTO allocation KEY(workstream_id, employee_id) VALUES (?, ?, ?)")
                    .params(workstream, employee, role).update();
        }
        return "redirect:/settings?month=" + selected + "#allocations";
    }

    @PostMapping("/availability")
    public String availability(@RequestParam String month, @RequestParam int employee, @RequestParam int weeklyOff,
                               @RequestParam String offType, @RequestParam(defaultValue = "false") boolean holidayOff) {
        YearMonth selected = parseMonth(month);
        verifyEmployee(employee);
        require(weeklyOff >= 1 && weeklyOff <= 7 && Set.of("FIXED", "PREFERRED").contains(offType), "Invalid weekly off.");
        db.sql("UPDATE employee SET weekly_off=?, off_type=?, holiday_off=? WHERE id=?")
                .params(weeklyOff, offType, holidayOff, employee).update();
        return "redirect:/settings?month=" + selected + "#availability";
    }

    @PostMapping("/absence")
    public String absence(@RequestParam int employee, @RequestParam LocalDate day, @RequestParam String kind,
                          @RequestParam String status, @RequestParam(defaultValue = "false") boolean demo) {
        verifyEmployee(employee);
        if (status.equals("REMOVE")) {
            db.sql("DELETE FROM absence WHERE employee_id=? AND work_day=?").params(employee, day).update();
        } else {
            require(Set.of("LEAVE", "COMP_OFF", "UNAVAILABLE").contains(kind), "Unknown absence type.");
            require(Set.of("APPROVED", "PENDING").contains(status), "Unknown approval state.");
            db.sql("MERGE INTO absence KEY(employee_id, work_day) VALUES (?, ?, ?, ?)")
                    .params(employee, day, kind, status).update();
        }
        return demo ? "redirect:/?month=" + YearMonth.from(day) + "&day=" + day + "&view=brand&id=1"
                : "redirect:/settings?month=" + YearMonth.from(day) + "#absences";
    }

    @PostMapping("/holiday")
    public String holiday(@RequestParam String month, @RequestParam LocalDate day,
                          @RequestParam String name, @RequestParam String action) {
        YearMonth selected = parseMonth(month);
        if (action.equals("REMOVE")) {
            db.sql("DELETE FROM holiday WHERE work_day=?").param(day).update();
        } else {
            require(action.equals("SAVE") && !name.isBlank() && name.length() <= 100, "Enter a holiday name.");
            db.sql("MERGE INTO holiday KEY(work_day) VALUES (?, ?)").params(day, name.strip()).update();
        }
        return "redirect:/settings?month=" + selected + "#holidays";
    }

    @PostMapping("/rule")
    public String rule(@RequestParam String month, @RequestParam int workstream, @RequestParam String operatingRule,
                       @RequestParam LocalTime starts, @RequestParam LocalTime ends,
                       @RequestParam int minimum, @RequestParam(required = false) Integer saturdayMinimum) {
        YearMonth selected = parseMonth(month);
        require(Set.of("DAILY", "NO_HOLIDAYS", "NO_SUNDAY_HOLIDAY").contains(operatingRule), "Unknown operating rule.");
        require(starts.isBefore(ends), "Shift end must be later than its start.");
        require(minimum >= 1 && minimum <= 30 && (saturdayMinimum == null || saturdayMinimum >= 1 && saturdayMinimum <= 30),
                "Staffing minimum must be between 1 and 30.");
        int updated = db.sql("""
                UPDATE workstream SET operating_rule=?, starts=?, ends=?, minimum_staff=?, saturday_minimum=? WHERE id=?
                """).params(operatingRule, starts, ends, minimum, saturdayMinimum, workstream).update();
        require(updated == 1, "Unknown brand process.");
        return "redirect:/settings?month=" + selected + "#rules";
    }

    private void verifyEmployee(int employee) {
        require(exists("SELECT COUNT(*) FROM employee WHERE id=?", employee), "Unknown employee.");
    }

    private boolean exists(String query, Object... values) {
        return db.sql(query).params(values).query(Integer.class).single() > 0;
    }

    private YearMonth parseMonth(String value) {
        try {
            YearMonth month = YearMonth.parse(value);
            require(month.getYear() >= 1900 && month.getYear() <= 9999, "Choose a year between 1900 and 9999.");
            return month;
        } catch (DateTimeParseException ignored) {
            throw bad("Choose a month in YYYY-MM format.");
        }
    }

    private void require(boolean condition, String message) {
        if (!condition) throw bad(message);
    }

    private ResponseStatusException bad(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
