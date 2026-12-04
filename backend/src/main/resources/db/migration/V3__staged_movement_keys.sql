CREATE INDEX import_row_staged_identity
    ON import_row (import_id, merchant_id, external_id)
    WHERE outcome = 'STAGED';
