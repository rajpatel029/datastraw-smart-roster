package in.datastraw.roster;

import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RosterService {
    public record Label(int id, String name) {}
    public record Employee(int id, String name, int podId, String podName, String leadName,
                           int weeklyOff, String offType, boolean holidayOff) {}
    public record Work(int id, int brandId, String brand, int processId, String process,
                       String operatingRule, LocalTime starts, LocalTime ends,
                       int minimumStaff, Integer saturdayMinimum) {
        String title() { return brand + " / " + process; }
        int required(LocalDate day, boolean holiday) {
            if (holiday && !operatingRule.equals("DAILY")) return 0;
            if (day.getDayOfWeek() == DayOfWeek.SUNDAY && operatingRule.equals("NO_SUNDAY_HOLIDAY")) return 0;
            return day.getDayOfWeek() == DayOfWeek.SATURDAY && saturdayMinimum != null
                    ? saturdayMinimum : minimumStaff;
        }
        boolean overlaps(Work other) {
            return starts.isBefore(other.ends) && other.starts.isBefore(ends);
        }
    }
    public record Allocation(int workstreamId, int employeeId, String role) {}
    public record Holiday(LocalDate workDay, String name) {}
    public record Absence(int employeeId, LocalDate workDay, String kind, String status) {}
    public record Edit(LocalDate workDay, int workstreamId, int employeeId, String action) {}
    public record Shift(int employeeId, String name, String reason, boolean manual, boolean preferredOff) {
        public boolean valid() { return reason.isEmpty(); }
    }
    public record Candidate(int id, String name, String detail) {}
    public record Coverage(Work work, int required, List<Shift> shifts, List<Candidate> candidates) {
        public long staffed() { return shifts.stream().filter(Shift::valid).count(); }
        public String status() {
            if (required == 0) return "Closed";
            if (staffed() == 0) return "Uncovered";
            return staffed() < required ? "Understaffed" : "Covered";
        }
        public boolean hasIssue() {
            return staffed() < required || shifts.stream().anyMatch(shift -> !shift.valid());
        }
    }
    public record Day(LocalDate date, String holiday, List<Coverage> coverage, Map<Integer, String> availability) {}
    public record Plan(List<Day> days, List<Work> work, List<Employee> employees, List<Allocation> allocations,
                       List<Absence> absences, List<Holiday> holidays, List<Edit> edits) {}
    private record Job(Work work, Employee employee, boolean manual) {}

    private final JdbcClient db;

    public RosterService(JdbcClient db) { this.db = db; }

    public List<Label> pods() {
        return db.sql("SELECT p.id, p.name || ' / ' || e.name AS name FROM pod p JOIN employee e ON e.id=p.lead_id ORDER BY p.id")
                .query(Label.class).list();
    }
    public List<Label> brands() { return db.sql("SELECT id,name FROM brand ORDER BY id").query(Label.class).list(); }
    public List<Label> processes() { return db.sql("SELECT id,name FROM process_type ORDER BY id").query(Label.class).list(); }

    public boolean generated(YearMonth month) {
        return db.sql("SELECT COUNT(*) FROM roster_month WHERE month_start=?")
                .param(month.atDay(1)).query(Integer.class).single() > 0;
    }

    @Transactional(isolation = Isolation.REPEATABLE_READ, readOnly = true)
    public Plan plan(YearMonth month, boolean generated) {
        var work = db.sql("""
                SELECT w.id, w.brand_id, b.name AS brand, w.process_id, p.name AS process,
                       w.operating_rule, w.starts, w.ends, w.minimum_staff, w.saturday_minimum
                FROM workstream w JOIN brand b ON b.id=w.brand_id JOIN process_type p ON p.id=w.process_id
                ORDER BY w.id
                """).query(Work.class).list();
        var employees = db.sql("""
                SELECT e.id, e.name, e.pod_id, p.name AS pod_name, l.name AS lead_name,
                       e.weekly_off, e.off_type, e.holiday_off
                FROM employee e JOIN pod p ON p.id=e.pod_id JOIN employee l ON l.id=p.lead_id ORDER BY e.id
                """).query(Employee.class).list();
        var allocations = db.sql("SELECT * FROM allocation ORDER BY workstream_id, employee_id").query(Allocation.class).list();
        var holidays = db.sql("SELECT * FROM holiday ORDER BY work_day").query(Holiday.class).list();
        var absences = db.sql("SELECT * FROM absence WHERE work_day BETWEEN ? AND ? ORDER BY work_day, employee_id")
                .params(month.atDay(1), month.atEndOfMonth()).query(Absence.class).list();
        var edits = db.sql("SELECT * FROM schedule_edit WHERE work_day BETWEEN ? AND ? ORDER BY work_day, workstream_id, employee_id")
                .params(month.atDay(1), month.atEndOfMonth()).query(Edit.class).list();
        var days = new ArrayList<Day>();
        if (generated) {
            for (int i = 1; i <= month.lengthOfMonth(); i++) {
                days.add(scheduleDay(month.atDay(i), work, employees, allocations, holidays, absences, edits));
            }
        }
        return new Plan(days, work, employees, allocations, absences, holidays, edits);
    }

    private Day scheduleDay(LocalDate day, List<Work> work, List<Employee> employees, List<Allocation> allocations,
                            List<Holiday> holidays, List<Absence> absences, List<Edit> edits) {
        String holiday = holidays.stream().filter(h -> h.workDay().equals(day)).map(Holiday::name).findFirst().orElse("");
        var availability = new LinkedHashMap<Integer, String>();
        var primary = new HashMap<Integer, List<Employee>>();
        var jobs = new ArrayList<Job>();
        for (Employee employee : employees) {
            availability.put(employee.id(), availability(employee, day, !holiday.isEmpty(), absences));
        }
        for (Work stream : work) {
            primary.put(stream.id(), employees.stream()
                    .filter(e -> hasAllocation(allocations, stream.id(), e.id(), "PRIMARY"))
                    .filter(e -> !hardOff(availability.get(e.id())))
                    .filter(e -> !edited(edits, day, stream, e, "EXCLUDE"))
                    .sorted(Comparator.comparing(e -> !availability.get(e.id()).equals("Available")))
                    .toList());
            employees.stream().filter(e -> edited(edits, day, stream, e, "ASSIGN"))
                    .forEach(e -> jobs.add(new Job(stream, e, true)));
        }

        // Cover constrained work first. Automatic allocation only uses qualified primary staff.
        var ordered = work.stream().filter(w -> w.required(day, !holiday.isEmpty()) > 0)
                .sorted(Comparator.comparingInt(w -> primary.get(w.id()).size() - w.required(day, !holiday.isEmpty())))
                .toList();
        for (Work stream : ordered) {
            long staffed = jobs.stream().filter(j -> j.work().id() == stream.id())
                    .filter(j -> problem(j, jobs, day, !holiday.isEmpty(), allocations, availability).isEmpty()).count();
            for (Employee candidate : primary.get(stream.id())) {
                if (staffed >= stream.required(day, !holiday.isEmpty())) break;
                if (busy(candidate, stream, jobs)) continue;
                jobs.add(new Job(stream, candidate, false));
                staffed++;
            }
        }

        var coverage = new ArrayList<Coverage>();
        for (Work stream : work) {
            var shifts = jobs.stream().filter(j -> j.work().id() == stream.id())
                    .map(j -> new Shift(j.employee().id(), j.employee().name(),
                            problem(j, jobs, day, !holiday.isEmpty(), allocations, availability), j.manual(),
                            availability.get(j.employee().id()).equals("Preferred off")))
                    .toList();
            var options = new ArrayList<Candidate>();
            for (Employee employee : employees) {
                if (!hasAllocation(allocations, stream.id(), employee.id(), null)) continue;
                String status = availability.get(employee.id());
                String detail = shifts.stream().anyMatch(s -> s.employeeId() == employee.id()) ? "Scheduled" :
                        hardOff(status) ? status : busy(employee, stream, jobs) ? "Overlapping assignment" :
                        edited(edits, day, stream, employee, "EXCLUDE") ? "Manually excluded" :
                        (hasAllocation(allocations, stream.id(), employee.id(), "BACKUP") ? "Backup available" : "Available");
                options.add(new Candidate(employee.id(), employee.name(), detail));
            }
            coverage.add(new Coverage(stream, stream.required(day, !holiday.isEmpty()), shifts, options));
        }
        return new Day(day, holiday, coverage, availability);
    }

    private String availability(Employee employee, LocalDate day, boolean holiday, List<Absence> absences) {
        for (Absence absence : absences) {
            if (absence.employeeId() == employee.id() && absence.workDay().equals(day) && absence.status().equals("APPROVED")) {
                return switch (absence.kind()) {
                    case "COMP_OFF" -> "Approved comp-off";
                    case "LEAVE" -> "Approved leave";
                    default -> "Unavailable";
                };
            }
        }
        if (holiday && employee.holidayOff()) return "Public holiday off";
        if (employee.weeklyOff() == day.getDayOfWeek().getValue()) {
            return employee.offType().equals("FIXED") ? "Weekly off" : "Preferred off";
        }
        return "Available";
    }

    private boolean hardOff(String status) {
        return !status.equals("Available") && !status.equals("Preferred off");
    }

    private boolean busy(Employee candidate, Work stream, List<Job> jobs) {
        return jobs.stream().anyMatch(j -> j.employee().id() == candidate.id() && j.work().overlaps(stream));
    }

    private String problem(Job job, List<Job> jobs, LocalDate day, boolean holiday,
                           List<Allocation> allocations, Map<Integer, String> availability) {
        var reasons = new ArrayList<String>();
        int employee = job.employee().id();
        if (job.work().required(day, holiday) == 0) reasons.add("Client closed");
        if (!hasAllocation(allocations, job.work().id(), employee, null)) reasons.add("No resource allocation");
        if (hardOff(availability.get(employee))) reasons.add(availability.get(employee));
        jobs.stream().filter(other -> other != job && other.employee().id() == employee
                        && job.work().overlaps(other.work()))
                .forEach(other -> reasons.add("Overlaps " + other.work().title()));
        return String.join(", ", reasons);
    }

    private boolean edited(List<Edit> edits, LocalDate day, Work work, Employee employee, String action) {
        return edits.stream().anyMatch(e -> e.workDay().equals(day) && e.workstreamId() == work.id()
                && e.employeeId() == employee.id() && e.action().equals(action));
    }

    private boolean hasAllocation(List<Allocation> allocations, int stream, int employee, String role) {
        return allocations.stream().anyMatch(a -> a.workstreamId() == stream && a.employeeId() == employee
                && (role == null || a.role().equals(role)));
    }
}
