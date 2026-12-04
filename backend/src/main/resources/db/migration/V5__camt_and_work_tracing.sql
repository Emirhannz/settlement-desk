ALTER TABLE work_item ADD COLUMN traceparent varchar(55);

ALTER TABLE bank_import DROP CONSTRAINT bank_import_origin_check;
ALTER TABLE bank_import ADD CHECK (origin IN ('CSV', 'REST', 'CAMT053'));

ALTER TABLE bank_run DROP CONSTRAINT bank_run_outcome_check;
ALTER TABLE bank_run ADD CHECK (outcome IN
    ('WAITING', 'VERIFIED', 'VERIFIED_LATE', 'MISSING', 'MISMATCH', 'AMBIGUOUS', 'UNRESOLVED_REFERENCE'));
