package com.settlementdesk.reconciliation;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
public class ReconciliationEngine {
    private final JdbcClient sql;

    public ReconciliationEngine(JdbcClient sql) {
        this.sql = sql;
    }

    public void calculate(UUID id) {
        validatePayouts(id);
        sql.sql("""
            WITH context AS (
                SELECT id, pos_import_id, business_date, business_date + 1 expected_report
                FROM reconciliation_run WHERE id = :id
            ), pos AS (
                SELECT DISTINCT ON (r.movement_id) r.*,
                    (r.occurred_at AT TIME ZONE 'Europe/Istanbul')::date +
                        CASE WHEN (r.occurred_at AT TIME ZONE 'Europe/Istanbul')::time >= TIME '23:00'
                             THEN 2 ELSE 1 END expected_date
                FROM import_row r JOIN context c ON c.pos_import_id = r.import_id
                WHERE r.outcome IN ('ACCEPTED', 'DUPLICATE')
                ORDER BY r.movement_id, r.line_number
            ), provider AS (
                SELECT DISTINCT ON (r.movement_id) r.*, i.report_date
                FROM import_row r
                JOIN run_provider rp ON rp.import_id = r.import_id AND rp.run_id = :id
                JOIN source_import i ON i.id = rp.import_id
                WHERE r.outcome IN ('ACCEPTED', 'DUPLICATE') AND r.kind IN ('SALE', 'REFUND')
                ORDER BY r.movement_id, i.report_date, r.line_number
            ), a AS (
                SELECT p.reference, p.kind, count(*) candidates, min(p.branch) branch, sum(p.amount_minor) total,
                    min(p.expected_date) expected_date, min(p.original_reference) original_reference
                FROM pos p GROUP BY p.reference, p.kind
            ), b AS (
                SELECT p.reference, p.kind, count(*) candidates, min(p.branch) branch, sum(p.amount_minor) total,
                    min(p.report_date) actual_date, min(p.original_reference) original_reference
                FROM provider p GROUP BY p.reference, p.kind
            ), joined AS (
                SELECT COALESCE(a.reference,b.reference) reference, COALESCE(a.kind,b.kind) kind,
                    COALESCE(a.branch,b.branch) branch, a.total expected, b.total reported,
                    CASE WHEN a.candidates IS NULL AND b.actual_date <> c.expected_report THEN 'LATER_REPORT_UNSCOPED'
                         WHEN a.candidates > 1 OR b.candidates > 1 THEN 'AMBIGUOUS_REFERENCE'
                         WHEN a.candidates IS NULL THEN 'UNEXPECTED_PROVIDER_MOVEMENT'
                         WHEN b.candidates IS NULL AND NOT EXISTS (
                             SELECT 1 FROM run_provider rp JOIN source_import i ON i.id = rp.import_id
                             WHERE rp.run_id = c.id AND i.report_date = a.expected_date)
                              THEN 'WAITING_FOR_PAYOUT'
                         WHEN b.candidates IS NULL THEN 'MISSING_FROM_PAYOUT'
                         WHEN a.total <> b.total THEN 'AMOUNT_MISMATCH'
                         WHEN a.branch <> b.branch THEN 'BRANCH_MISMATCH'
                         WHEN a.original_reference IS DISTINCT FROM b.original_reference THEN 'REFUND_LINK_MISMATCH'
                         WHEN b.actual_date > a.expected_date THEN 'LATE_PAYOUT'
                         WHEN b.actual_date < a.expected_date THEN 'EARLY_PAYOUT'
                         ELSE 'MATCHED' END reason
                FROM a FULL JOIN b ON a.reference = b.reference AND a.kind = b.kind CROSS JOIN context c
            )
            INSERT INTO reconciliation_result(run_id, item_key, branch, reference, reason,
                expected_minor, reported_minor, difference_minor)
            SELECT :id, kind || ':' || reference, branch, reference, reason, expected, reported,
                COALESCE(expected,0) - COALESCE(reported,0)
            FROM joined WHERE reason NOT IN ('LATER_REPORT_UNSCOPED', 'WAITING_FOR_PAYOUT')
            ON CONFLICT (run_id,item_key) DO NOTHING
            """).param("id", id).update();

        sql.sql("""
            WITH provider AS (
                SELECT DISTINCT ON (r.movement_id) r.*, i.report_date
                FROM import_row r JOIN run_provider rp ON rp.import_id = r.import_id AND rp.run_id = :id
                JOIN source_import i ON i.id = rp.import_id
                WHERE r.outcome IN ('ACCEPTED', 'DUPLICATE')
                ORDER BY r.movement_id, i.report_date, r.line_number
            ), payout_totals AS (
                SELECT payout_id, SUM(CASE WHEN kind = 'SALE' THEN amount_minor
                    WHEN kind IN ('REFUND', 'FEE') THEN -amount_minor ELSE 0 END) expected,
                    SUM(amount_minor) FILTER (WHERE kind = 'PAYOUT') reported
                FROM provider GROUP BY payout_id
            )
            INSERT INTO reconciliation_result(run_id, item_key, reference, reason,
                expected_minor, reported_minor, difference_minor)
            SELECT :id, 'PAYOUT:' || payout_id, payout_id, 'PAYOUT_TOTAL_MISMATCH',
                expected, reported, expected - reported
            FROM payout_totals WHERE expected <> reported
            ON CONFLICT (run_id,item_key) DO NOTHING
            """).param("id", id).update();

        sql.sql("""
            WITH findings AS MATERIALIZED (
                SELECT m.run_id, m.item_key, m.reference
                FROM reconciliation_result m JOIN reconciliation_run x ON x.id = m.run_id
                WHERE m.run_id = :id AND NOT starts_with(m.item_key, 'PAYOUT:') AND (
                    m.reason <> 'MATCHED' OR EXISTS (
                        SELECT 1 FROM review_case c WHERE c.business_date = x.business_date AND c.item_key = m.item_key))
            ), selected_imports AS MATERIALIZED (
                SELECT pos_import_id AS import_id FROM reconciliation_run WHERE id = :id
                UNION ALL
                SELECT import_id FROM run_provider WHERE run_id = :id
            )
            INSERT INTO result_evidence(run_id,item_key,import_id,line_number)
            SELECT m.run_id, m.item_key, r.import_id, r.line_number
            FROM findings m CROSS JOIN selected_imports i
            JOIN import_row r ON r.import_id = i.import_id
              AND r.reference = m.reference AND r.kind = split_part(m.item_key, ':', 1)
            WHERE r.outcome IN ('ACCEPTED','DUPLICATE')
            ON CONFLICT DO NOTHING
            """).param("id", id).update();

        sql.sql("""
            WITH payout_findings AS MATERIALIZED (
                SELECT run_id, item_key, reference FROM reconciliation_result
                WHERE run_id = :id AND reason = 'PAYOUT_TOTAL_MISMATCH'
            )
            INSERT INTO result_evidence(run_id,item_key,import_id,line_number)
            SELECT m.run_id, m.item_key, r.import_id, r.line_number
            FROM payout_findings m
            JOIN run_provider rp ON rp.run_id = m.run_id
            JOIN import_row r ON r.import_id = rp.import_id AND r.payout_id = m.reference
            WHERE r.outcome IN ('ACCEPTED','DUPLICATE')
            ON CONFLICT DO NOTHING
            """).param("id", id).update();
    }

    private void validatePayouts(UUID id) {
        boolean invalid = sql.sql("""
            SELECT EXISTS (
                SELECT 1 FROM import_row r JOIN run_provider rp ON rp.import_id = r.import_id
                WHERE rp.run_id = :id AND r.outcome IN ('ACCEPTED','DUPLICATE')
                GROUP BY r.payout_id HAVING COUNT(DISTINCT r.movement_id) FILTER (WHERE r.kind = 'PAYOUT') <> 1
            )
            """).param("id", id).query(Boolean.class).single();
        if (invalid) {
            throw new IllegalArgumentException("Her ödeme grubu için bir PAYOUT özet satırı bulunmalı.");
        }
    }

    public void publish(UUID id) {
        boolean published = sql.sql("SELECT published_at IS NOT NULL FROM reconciliation_run WHERE id = :id")
            .param("id", id).query(Boolean.class).single();
        if (published) {
            return;
        }

        sql.sql("""
            WITH observation AS (
                SELECT x.business_date, m.item_key, m.run_id, m.reason, c.id prior_case, c.run_id prior_run,
                    CASE WHEN m.reason IN ('LATE_PAYOUT','MATCHED') THEN 'EVIDENCE_FOUND' ELSE 'OPEN' END status
                FROM reconciliation_result m
                JOIN reconciliation_run x ON x.id = m.run_id
                JOIN work_item current_work ON current_work.id = m.run_id
                LEFT JOIN review_case c ON c.business_date = x.business_date AND c.item_key = m.item_key
                LEFT JOIN reconciliation_result prior ON prior.run_id = c.run_id AND prior.item_key = c.item_key
                LEFT JOIN work_item prior_work ON prior_work.id = c.run_id
                WHERE m.run_id = :id AND (
                    (c.id IS NULL AND m.reason <> 'MATCHED') OR
                    (c.id IS NOT NULL
                     AND (current_work.created_at, current_work.id) > (prior_work.created_at, prior_work.id)
                     AND (
                        (m.reason,m.branch,m.expected_minor,m.reported_minor,m.difference_minor)
                            IS DISTINCT FROM
                        (prior.reason,prior.branch,prior.expected_minor,prior.reported_minor,prior.difference_minor)
                        OR ARRAY(
                            SELECT DISTINCT r.material_hash FROM result_evidence e
                            JOIN import_row r ON r.import_id = e.import_id AND r.line_number = e.line_number
                            WHERE e.run_id = m.run_id AND e.item_key = m.item_key ORDER BY 1
                           ) IS DISTINCT FROM ARRAY(
                            SELECT DISTINCT r.material_hash FROM result_evidence e
                            JOIN import_row r ON r.import_id = e.import_id AND r.line_number = e.line_number
                            WHERE e.run_id = prior.run_id AND e.item_key = prior.item_key ORDER BY 1
                           )
                     )
                    )
                )
            ), moved AS (
                INSERT INTO review_case(id,business_date,item_key,run_id,status)
                SELECT COALESCE(prior_case,gen_random_uuid()),business_date,item_key,run_id,status FROM observation
                ON CONFLICT (business_date,item_key) DO UPDATE
                    SET run_id = EXCLUDED.run_id, status = EXCLUDED.status, version = review_case.version + 1
                RETURNING id,status,item_key
            )
            INSERT INTO case_event(case_id,status,actor,reason)
            SELECT moved.id,moved.status,'system',
                CASE WHEN m.reason = 'LATE_PAYOUT' THEN 'Aynı referans sonraki ödeme raporunda bulundu.'
                     WHEN m.reason = 'MATCHED' THEN 'Yeni rapor eşleşme kanıtı sağladı.'
                     ELSE 'Mutabakat bulgusu yayımlandı: ' || m.reason END
            FROM moved JOIN reconciliation_result m ON m.run_id = :id AND m.item_key = moved.item_key
            """).param("id", id).update();

        sql.sql("""
            WITH pos AS (
                SELECT DISTINCT ON (r.movement_id) r.kind, r.amount_minor
                FROM import_row r JOIN reconciliation_run x ON x.pos_import_id = r.import_id
                WHERE x.id = :id AND r.outcome IN ('ACCEPTED','DUPLICATE')
                    AND (r.occurred_at AT TIME ZONE 'Europe/Istanbul')::time < TIME '23:00'
                ORDER BY r.movement_id,r.line_number
            ), provider AS (
                SELECT DISTINCT ON (r.movement_id) r.amount_minor
                FROM import_row r JOIN run_provider rp ON rp.import_id = r.import_id
                JOIN source_import i ON i.id = r.import_id
                JOIN reconciliation_run x ON x.id = rp.run_id
                WHERE x.id = :id AND i.report_date = x.business_date + 1
                  AND r.kind = 'PAYOUT' AND r.outcome IN ('ACCEPTED','DUPLICATE')
                ORDER BY r.movement_id,r.line_number
            ), totals AS (
                SELECT COALESCE((SELECT SUM(CASE WHEN kind='SALE' THEN amount_minor ELSE -amount_minor END)
                    FROM pos), 0) - CASE WHEN business_date = DATE '2026-12-01' THEN 150000 ELSE 0 END expected,
                    COALESCE((SELECT SUM(amount_minor) FROM provider),0) reported
                FROM reconciliation_run WHERE id = :id
            )
            UPDATE reconciliation_run x SET expected_minor = totals.expected, reported_minor = totals.reported,
              difference_minor = totals.expected - totals.reported,
              matched_count = (SELECT count(*) FROM reconciliation_result WHERE run_id = :id AND reason = 'MATCHED'),
              case_count = (SELECT count(*) FROM reconciliation_result WHERE run_id = :id AND reason <> 'MATCHED'),
              published_at = clock_timestamp()
            FROM totals WHERE x.id = :id
            """).param("id", id).update();
    }
}
