-- inventory module
create table medications (
    id        varchar(40) primary key,
    name      text        not null,
    category  text        not null,
    available int         not null check (available >= 0)
);

create table stock_reservations (
    order_id      uuid        not null,
    medication_id varchar(40) not null references medications (id),
    quantity      int         not null check (quantity > 0),
    primary key (order_id, medication_id)
);

-- order module
create sequence ticket_seq;

create table orders (
    id              uuid primary key,
    ticket          varchar(10) not null,
    patient_name    text        not null,
    status          varchar(30) not null,
    previous_status varchar(30),
    note            text,
    created_at      timestamptz not null default now(),
    updated_at      timestamptz not null default now()
);

create index orders_status_idx on orders (status, created_at);

create table order_items (
    order_id      uuid        not null references orders (id),
    medication_id varchar(40) not null references medications (id),
    quantity      int         not null check (quantity > 0),
    primary key (order_id, medication_id)
);

-- messaging: transactional outbox
create table outbox (
    id           bigserial primary key,
    routing_key  text        not null,
    payload      text        not null,
    created_at   timestamptz not null default now(),
    published_at timestamptz
);

create index outbox_unpublished_idx on outbox (id) where published_at is null;

insert into medications (id, name, category, available) values
    ('amoxicillin',  'Amoxicillin 500 mg',  'Antibiotic',     50),
    ('ibuprofen',    'Ibuprofen 400 mg',    'Pain relief',    100),
    ('lisinopril',   'Lisinopril 10 mg',    'Blood pressure', 40),
    ('metformin',    'Metformin 850 mg',    'Diabetes',       60),
    ('atorvastatin', 'Atorvastatin 20 mg',  'Cholesterol',    3),  -- deliberately low to demo "out of stock"
    ('cetirizine',   'Cetirizine 10 mg',    'Allergy',        30),
    ('omeprazole',   'Omeprazole 20 mg',    'Acid reflux',    25);
