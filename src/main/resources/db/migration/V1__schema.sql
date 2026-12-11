CREATE TABLE pod (
    id INTEGER PRIMARY KEY,
    name VARCHAR(80) NOT NULL UNIQUE,
    lead_id INTEGER NOT NULL
);

CREATE TABLE employee (
    id INTEGER PRIMARY KEY,
    name VARCHAR(80) NOT NULL,
    pod_id INTEGER NOT NULL REFERENCES pod(id),
    weekly_off INTEGER NOT NULL CHECK (weekly_off BETWEEN 1 AND 7),
    off_type VARCHAR(10) NOT NULL CHECK (off_type IN ('FIXED', 'PREFERRED')),
    holiday_off BOOLEAN NOT NULL,
    UNIQUE (pod_id, id)
);

CREATE TABLE brand (id INTEGER PRIMARY KEY, name VARCHAR(80) NOT NULL UNIQUE);
CREATE TABLE process_type (id INTEGER PRIMARY KEY, name VARCHAR(80) NOT NULL UNIQUE);

CREATE TABLE workstream (
    id INTEGER PRIMARY KEY,
    brand_id INTEGER NOT NULL REFERENCES brand(id),
    process_id INTEGER NOT NULL REFERENCES process_type(id),
    operating_rule VARCHAR(24) NOT NULL CHECK (operating_rule IN ('DAILY', 'NO_HOLIDAYS', 'NO_SUNDAY_HOLIDAY')),
    starts TIME NOT NULL,
    ends TIME NOT NULL,
    minimum_staff INTEGER NOT NULL CHECK (minimum_staff BETWEEN 1 AND 30),
    saturday_minimum INTEGER CHECK (saturday_minimum BETWEEN 1 AND 30),
    CHECK (starts < ends),
    UNIQUE (brand_id, process_id)
);

CREATE TABLE allocation (
    workstream_id INTEGER NOT NULL REFERENCES workstream(id),
    employee_id INTEGER NOT NULL REFERENCES employee(id),
    role VARCHAR(8) NOT NULL CHECK (role IN ('PRIMARY', 'BACKUP')),
    PRIMARY KEY (workstream_id, employee_id)
);

CREATE TABLE holiday (work_day DATE PRIMARY KEY, name VARCHAR(100) NOT NULL);

CREATE TABLE absence (
    employee_id INTEGER NOT NULL REFERENCES employee(id),
    work_day DATE NOT NULL,
    kind VARCHAR(12) NOT NULL CHECK (kind IN ('LEAVE', 'COMP_OFF', 'UNAVAILABLE')),
    status VARCHAR(8) NOT NULL CHECK (status IN ('PENDING', 'APPROVED')),
    PRIMARY KEY (employee_id, work_day)
);

CREATE TABLE roster_month (month_start DATE PRIMARY KEY);

CREATE TABLE schedule_edit (
    work_day DATE NOT NULL,
    workstream_id INTEGER NOT NULL REFERENCES workstream(id),
    employee_id INTEGER NOT NULL REFERENCES employee(id),
    action VARCHAR(8) NOT NULL CHECK (action IN ('ASSIGN', 'EXCLUDE')),
    PRIMARY KEY (work_day, workstream_id, employee_id)
);
