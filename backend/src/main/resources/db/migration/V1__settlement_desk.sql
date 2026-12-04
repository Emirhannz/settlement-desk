CREATE TABLE work_item (
    id uuid PRIMARY KEY,
    kind text NOT NULL CHECK (kind IN ('IMPORT', 'RECONCILIATION')),
    status text NOT NULL CHECK (status IN ('QUEUED', 'RUNNING', 'COMPLETED', 'FAILED', 'RECOVERY_REQUIRED')),
    created_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    error text
);
CREATE INDEX work_queue ON work_item (created_at, id) WHERE status = 'QUEUED';

CREATE TABLE source_import (
    id uuid PRIMARY KEY REFERENCES work_item(id),
    source text NOT NULL CHECK (source IN ('POS', 'PROVIDER')),
    report_date date NOT NULL,
    filename text NOT NULL,
    content_hash char(64) NOT NULL,
    total_rows int NOT NULL DEFAULT 0,
    accepted_rows int NOT NULL DEFAULT 0,
    rejected_rows int NOT NULL DEFAULT 0,
    duplicate_rows int NOT NULL DEFAULT 0,
    UNIQUE (source, report_date, content_hash)
);

CREATE TABLE movement (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    source text NOT NULL,
    merchant_id text NOT NULL,
    external_id text NOT NULL,
    material_hash char(64) NOT NULL,
    first_import_id uuid NOT NULL REFERENCES source_import(id),
    first_line_number int NOT NULL,
    UNIQUE (source, merchant_id, external_id)
);

CREATE TABLE import_row (
    import_id uuid NOT NULL REFERENCES source_import(id),
    line_number int NOT NULL,
    movement_id bigint REFERENCES movement(id),
    merchant_id text,
    branch text,
    external_id text,
    reference text,
    original_reference text,
    kind text,
    occurred_at timestamptz,
    amount_minor bigint,
    currency text,
    payout_id text,
    material_hash char(64),
    outcome text NOT NULL CHECK (outcome IN ('STAGED', 'ACCEPTED', 'DUPLICATE', 'REJECTED')),
    error_code text,
    error_message text,
    PRIMARY KEY (import_id, line_number)
);
CREATE INDEX import_row_match ON import_row (import_id, reference, kind)
    WHERE outcome IN ('ACCEPTED', 'DUPLICATE');
CREATE INDEX import_row_payout ON import_row (import_id, payout_id)
    WHERE payout_id IS NOT NULL;
CREATE INDEX import_row_movement ON import_row (movement_id);

CREATE TABLE reconciliation_run (
    id uuid PRIMARY KEY REFERENCES work_item(id),
    business_date date NOT NULL,
    pos_import_id uuid NOT NULL REFERENCES source_import(id),
    manifest_hash char(64) NOT NULL UNIQUE,
    rule_version integer NOT NULL DEFAULT 1,
    expected_minor numeric(38, 0),
    reported_minor numeric(38, 0),
    difference_minor numeric(38, 0),
    matched_count integer NOT NULL DEFAULT 0,
    case_count integer NOT NULL DEFAULT 0,
    published_at timestamptz
);
CREATE INDEX reconciliation_run_date ON reconciliation_run (business_date, published_at);

CREATE TABLE run_provider (
    run_id uuid NOT NULL REFERENCES reconciliation_run(id),
    import_id uuid NOT NULL REFERENCES source_import(id),
    PRIMARY KEY (run_id, import_id)
);

CREATE TABLE reconciliation_result (
    run_id uuid NOT NULL REFERENCES reconciliation_run(id),
    item_key text NOT NULL,
    branch text,
    reference text NOT NULL,
    reason text NOT NULL,
    expected_minor numeric(38, 0),
    reported_minor numeric(38, 0),
    difference_minor numeric(38, 0),
    PRIMARY KEY (run_id, item_key)
);

CREATE TABLE result_evidence (
    run_id uuid NOT NULL,
    item_key text NOT NULL,
    import_id uuid NOT NULL,
    line_number int NOT NULL,
    PRIMARY KEY (run_id, item_key, import_id, line_number),
    FOREIGN KEY (run_id, item_key) REFERENCES reconciliation_result(run_id, item_key),
    FOREIGN KEY (import_id, line_number) REFERENCES import_row(import_id, line_number)
);

CREATE TABLE review_case (
    id uuid PRIMARY KEY,
    business_date date NOT NULL,
    item_key text NOT NULL,
    run_id uuid NOT NULL,
    status text NOT NULL CHECK (status IN ('OPEN', 'EVIDENCE_FOUND', 'CLOSED')),
    version bigint NOT NULL DEFAULT 0,
    UNIQUE (business_date, item_key),
    FOREIGN KEY (run_id, item_key) REFERENCES reconciliation_result(run_id, item_key)
);
CREATE INDEX review_case_status ON review_case (status, business_date, id);

CREATE TABLE case_event (
    id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    case_id uuid NOT NULL REFERENCES review_case(id),
    status text NOT NULL,
    actor text NOT NULL,
    reason text NOT NULL,
    created_at timestamptz NOT NULL DEFAULT clock_timestamp()
);
CREATE INDEX case_event_case ON case_event (case_id, id);
