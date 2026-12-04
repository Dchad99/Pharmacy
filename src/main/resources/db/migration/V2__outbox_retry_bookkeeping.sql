-- Outbox relay: retry bookkeeping per row, so one event the broker refuses can't hold back the others.
alter table outbox
    add column attempts        int         not null default 0,
    add column last_error      text,
    add column next_attempt_at timestamptz not null default now(),
    add column failed_at       timestamptz;  -- parked after too many attempts; the relay no longer picks it up

drop index outbox_unpublished_idx;
create index outbox_pending_idx on outbox (id) where published_at is null and failed_at is null;
