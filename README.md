# Datastraw Smart Roster Management System

A monthly roster planner for operations teams supporting multiple brands. The sample database includes 30 fictional employees, three pods, 25 brands, and 50 brand processes. Twenty brands (80%) have one dedicated primary employee. Five brands have two or three primary employees, with both split and shared responsibilities.

## Run in VS Code

Install a JDK (21 recommended) and Maven 3.9+. Open this folder in VS Code and run these commands in its terminal.

~~~powershell
java -version
mvn -version
mvn test
mvn spring-boot:run
~~~

Open [localhost:8080](http://localhost:8080). On the first run, Flyway creates and seeds `data/roster.mv.db`. Settings and date-specific edits survive a restart. Tests use separate in-memory databases. Stop the server with Ctrl+C. To start with fresh sample data while keeping your existing roster, stop the server and launch with a different H2 file path.

~~~powershell
$env:ROSTER_DB_URL = 'jdbc:h2:file:./data/practice'
mvn spring-boot:run
~~~

If Maven was downloaded into the Windows temporary directory during workspace setup, you can run it from PowerShell with `& (Join-Path $env:TEMP 'apache-maven-3.9.11/bin/mvn.cmd') spring-boot:run`.

## How the pieces fit together

A browser form calls a Spring MVC controller method. The controller uses `JdbcClient` to save edits to H2 and redirects to the roster. The service reads those SQL rows, calculates the schedule in Java, and returns data the controller hands to Thymeleaf. Thymeleaf fills the HTML template before Spring sends the page back. HTML forms and expandable details work without JavaScript.

| Relationship | Example |
| --- | --- |
| A pod has many employees and one lead from that pod | North includes Asha Rao, its lead |
| A brand has several workstreams | Juniper Home has Customer Support and Abandoned Cart Conversions |
| A process type can appear at many brands | Customer Support has different hours and operating days by brand |
| An allocation links an employee to a workstream | Asha is primary for both Juniper processes, and Meera is an allocated backup |
| A client rule says when work is due | Juniper processes close on Sundays and holidays |
| An absence or employee policy says who can work | Asha's approved leave blocks both shifts on December 8 |

Read in this order from the project root.

1. [SQL schema](src/main/resources/db/migration/V1__schema.sql), [sample data](src/main/resources/db/migration/V2__seed.sql), and [Copper Trail demo hours](src/main/resources/db/migration/V3__demo_backup_hours.sql).
2. [RosterService](src/main/java/in/datastraw/roster/RosterService.java), especially `scheduleDay`, `availability`, and `problem`.
3. [RosterController](src/main/java/in/datastraw/roster/RosterController.java) for GET and POST routes.
4. [Roster page](src/main/resources/templates/roster.html) and [settings page](src/main/resources/templates/settings.html) for what the browser displays.
5. [Seed test](src/test/java/in/datastraw/roster/SeedTest.java) and [roster integration test](src/test/java/in/datastraw/roster/RosterFlowTest.java) for runnable checks.

## Repeat the leave scenario

1. Select **December 2026**, click **Generate roster**, then **Open Juniper Home**. On Tuesday, December 8, Asha Rao covers Customer Support from 09:00 to 13:00 and Abandoned Cart Conversions from 14:00 to 18:00. Each requires one employee.
2. Click **Approve leave**. Both rows go from **Covered** to **Uncovered** because Asha is now unavailable across both shifts. Expand **See reasons and edit** to see Asha's approved leave and Meera Shah's availability.
3. Click **Assign** beside Meera on each row. She is allocated as a backup and her Copper Trail shifts end at 09:00 and 14:00, so the adjacent Juniper shifts fit. Coverage returns to **1 / 1 required**.
4. To repeat, reset Meera on both rows and use **Set leave to pending**. To see a conflict, assign Asha while her leave is approved. Her manual shift displays a conflict and contributes zero to the valid count. Use **Reset** beside her to clear the edit.

For more examples, compare **Pebble Lane** Customer Support and **Juniper Home** on December 25. Pebble Lane support stays open on public holidays. On Sunday, December 13, **Harbor Footwear** Customer Support needs two employees and has one, so it shows **Understaffed**. Use the company, pod, brand, process, and employee tabs to inspect the same calendar from different views.

## Approach note and assessment questions

1. **Data model.** Pods contain employees and reference an employee as lead. Brands connect to reusable process types through workstreams. Each workstream owns its hours, operating days, and minimum staffing. A many-to-many allocation table records qualified employees and their primary or backup role.
2. **Generation and validation.** For each day, Java builds work requirements from client rules and the holiday table, then builds availability from employee rules and approved absences. It loads manual edits and fills understaffed open workstreams, starting with the lowest margin of eligible primary staff above the minimum. It prefers employees who are available over employees with a preferred day off. Validation counts distinct valid scheduled employees and detects overlapping shifts, approved absences, fixed days off, employee holidays, closed work, and missing qualifications.
3. **Single- and multi-resource brands.** The scheduler uses the same allocation table for both. A sole primary can cover multiple nonoverlapping processes. A shared process can draw on multiple qualified primaries when its minimum requires them.
4. **When a sole employee is unavailable.** All affected workstreams show gaps on the relevant day. The candidate list shows employee availability and backup options. A manager can schedule a backup, change an allocation, or leave a gap visible when no feasible cover exists.
5. **Impossible or conflicting requirements.** Coverage rows distinguish uncovered work (zero valid staff) from understaffing (some valid staff below minimum). A conflicting manual assignment stays visible with a reason and contributes zero. The deterministic greedy scheduler can miss feasible arrangements that require moving an earlier automatic assignment.
6. **Automation and manager control.** Java recalculates the full selected month from saved rules and edits when it is opened. The manager controls leave approval, client rules, staffing allocations, and manual assignments or exclusions. Backup activation is a manager decision because it can move staff across client accounts.
7. **At twice the scale.** Index allocations and dated records by employee, workstream, and date, group candidates in memory before iterating, and measure generation before adding cached or persisted day results. Move to PostgreSQL and versioned roster snapshots if multiple instances or concurrent planning are needed.
8. **One more week.** Start with an optimization solver or a reassignment pass, tested against a set of deliberately constrained schedules. Then add draft and published versions with an audit trail.

## Scheduling assumptions

- One local, same-day shift window per workstream. Touching endpoints are allowed, and overnight shifts, labor-hour limits, and rest intervals are outside this model.
- One weekly-off day per employee, fixed or preferred. Employee public-holiday availability is separate from the client's closure rules. Absences cover full days and a pending absence does not reduce availability.
- A workstream can operate every day, close on public holidays, or close on Sundays and public holidays. There is an optional Saturday staffing minimum. The company holiday list contains one illustrative date and can be edited.
- Generate saves the month as a draft. Automatic assignments are derived from current rules when the draft opens. Saved manual assignments and exclusions survive regeneration. The app has no published snapshots or separate approval lifecycle for rosters.
- The central directory is seeded by SQL. Settings manage allocations and scheduling rules without code changes. To extend the directory locally, add a new numbered SQL migration with employees, brands, pods, or processes. The browser uses the directory dynamically.
- The app is a shared, single-instance assessment demo with fictional data and manager controls available to visitors. Each change affects the shared demo database.

## Package and deploy

Build and run the executable JAR locally.

~~~powershell
mvn package
java -jar target/smart-roster-1.0.0.jar
~~~

For a VPS or container host, run that JAR with Java 21, set `PORT` to the port the host routes traffic to, and put `ROSTER_DB_URL` on a writable persistent volume. Use one running instance and configure HTTPS on the hosting platform or reverse proxy.

For example, after authorizing publication, connect the source repository to a Render web service using the Docker runtime and this project's Dockerfile. Attach a paid persistent disk at `/var/data`, then set `ROSTER_DB_URL=jdbc:h2:file:/var/data/roster` in the service environment. Set `ROSTER_DB_PASSWORD` there if desired. Render routes requests to the service port and provides an HTTPS URL. Open the URL and run the December demo, then restart the service and verify the generated month and any test edits persisted. [Render web services](https://render.com/docs/web-services) · [Render persistent disks](https://render.com/docs/disks)

## 3–5 minute demo outline

- **0:00–0:40** Show the company month selector. Generate December 2026 and point out the three pods, calendar issue counts, and daily staffing table.
- **0:40–1:25** Compare Juniper and Pebble Lane on December 25. Show Harbor Footwear on December 13 for a two-person requirement with only one covered seat.
- **1:25–2:40** Open Juniper on December 8. Approve Asha's leave, explain both gaps, then assign Meera to both shifts. Show the two covered rows.
- **2:40–3:25** Visit pod, process, and employee views. Show Asha's approved leave and Meera's working schedule on the employee view.
- **3:25–4:10** Open Settings to show editable resource allocations, client rules, and weekly offs. Close with the decision to flag gaps and leave backup activation with the manager.

Submission requires the live URL, repository URL, demo recording, the applicant's LinkedIn profile URL, and a short approach note. The approach note above can be condensed to two or three sentences for the submission email.

