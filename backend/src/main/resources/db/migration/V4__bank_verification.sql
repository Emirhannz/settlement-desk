ALTER TABLE source_import ADD COLUMN origin text NOT NULL DEFAULT 'CSV' CHECK (origin IN ('CSV','SOAP'));
ALTER TABLE work_item DROP CONSTRAINT work_item_kind_check;
ALTER TABLE work_item ADD CHECK (kind IN ('IMPORT','RECONCILIATION','BANK_IMPORT','BANK_RECONCILIATION'));

CREATE TABLE bank_import (
    id uuid PRIMARY KEY REFERENCES work_item(id),
    statement_date date NOT NULL,
    account_code text NOT NULL,
    filename text NOT NULL,
    origin text NOT NULL CHECK (origin IN ('CSV','REST')),
    content_hash text NOT NULL,
    entry_count int,
    validation_error text,
    UNIQUE (account_code, statement_date, content_hash)
);

CREATE TABLE bank_entry (
    account_code text NOT NULL,
    entry_id text NOT NULL,
    payout_reference text,
    booked_date date NOT NULL,
    direction text NOT NULL CHECK (direction IN ('CREDIT','DEBIT')),
    amount_minor bigint NOT NULL CHECK (amount_minor > 0),
    currency text NOT NULL CHECK (currency = 'TRY'),
    PRIMARY KEY (account_code, entry_id)
);

CREATE TABLE bank_import_entry (
    import_id uuid NOT NULL REFERENCES bank_import(id),
    line_number int NOT NULL,
    account_code text NOT NULL,
    entry_id text NOT NULL,
    PRIMARY KEY (import_id, line_number),
    FOREIGN KEY (account_code, entry_id) REFERENCES bank_entry(account_code, entry_id)
);
CREATE INDEX bank_import_entry_identity ON bank_import_entry(import_id, account_code, entry_id);

CREATE TABLE bank_run (
    id uuid PRIMARY KEY REFERENCES work_item(id),
    provider_import_id uuid NOT NULL REFERENCES source_import(id),
    manifest text NOT NULL UNIQUE,
    payout_reference text NOT NULL,
    payout_date date NOT NULL,
    provider_line int NOT NULL,
    reported_minor bigint NOT NULL,
    bank_minor bigint,
    outcome text CHECK (outcome IN ('WAITING','VERIFIED','VERIFIED_LATE','MISSING','MISMATCH','AMBIGUOUS')),
    published_at timestamptz,
    FOREIGN KEY (provider_import_id, provider_line) REFERENCES import_row(import_id, line_number)
);

CREATE TABLE bank_run_import (
    run_id uuid NOT NULL REFERENCES bank_run(id),
    import_id uuid NOT NULL REFERENCES bank_import(id),
    PRIMARY KEY (run_id, import_id)
);

CREATE TABLE bank_case (
    id uuid PRIMARY KEY,
    payout_reference text NOT NULL,
    account_code text NOT NULL,
    run_id uuid NOT NULL REFERENCES bank_run(id),
    status text NOT NULL CHECK (status IN ('OPEN','EVIDENCE_FOUND','CLOSED')),
    version bigint NOT NULL DEFAULT 0,
    fingerprint text NOT NULL,
    UNIQUE (account_code, payout_reference)
);

CREATE TABLE bank_case_event (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    case_id uuid NOT NULL REFERENCES bank_case(id),
    run_id uuid NOT NULL REFERENCES bank_run(id),
    actor text NOT NULL,
    status text NOT NULL,
    reason text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE INDEX bank_case_event_lookup ON bank_case_event(case_id, id);
