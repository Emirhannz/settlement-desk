package com.settlementdesk.ingestion;

import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.sql.Types;
import java.util.List;
import java.util.UUID;

@Component
public class ImportWriter {
    private final JdbcClient sql;
    private final NamedParameterJdbcTemplate jdbc;

    public ImportWriter(JdbcClient sql, NamedParameterJdbcTemplate jdbc) {
        this.sql = sql;
        this.jdbc = jdbc;
    }

    public void stage(UUID id, List<? extends CsvContract.StageRow> rows) {
        var params = rows.stream().map(row -> new MapSqlParameterSource()
            .addValue("importId", id).addValue("lineNumber", row.lineNumber())
            .addValue("merchant", row.merchantId()).addValue("branch", row.branch())
            .addValue("external", row.externalId()).addValue("reference", row.reference())
            .addValue("original", row.originalReference()).addValue("kind", row.kind())
            .addValue("occurred", row.occurred(), Types.TIMESTAMP_WITH_TIMEZONE)
            .addValue("amount", row.amountMinor(), Types.BIGINT).addValue("currency", row.currency())
            .addValue("payout", row.payoutId()).addValue("hash", row.materialHash())
            .addValue("outcome", row.outcome()).addValue("errorCode", row.errorCode())
            .addValue("errorMessage", row.errorMessage())).toArray(MapSqlParameterSource[]::new);

        jdbc.batchUpdate("""
            INSERT INTO import_row(import_id, line_number, merchant_id, branch, external_id, reference,
              original_reference, kind, occurred_at, amount_minor, currency, payout_id,
              material_hash, outcome, error_code, error_message)
            VALUES (:importId, :lineNumber, :merchant, :branch, :external, :reference, :original,
              :kind, :occurred, :amount, :currency, :payout, :hash, :outcome, :errorCode, :errorMessage)
            ON CONFLICT (import_id, line_number) DO NOTHING
            """, params);
    }

    public void publish(UUID id) {
        int previouslyPublishedRows = sql.sql("SELECT total_rows FROM source_import WHERE id = :id")
            .param("id", id).query(Integer.class).single();
        if (previouslyPublishedRows > 0) {
            return;
        }
        validateReport(id);
        sql.sql("""
            WITH conflicting AS MATERIALIZED (
                SELECT merchant_id, external_id
                FROM import_row
                WHERE import_id = :id AND outcome = 'STAGED'
                GROUP BY merchant_id, external_id
                HAVING COUNT(DISTINCT material_hash) > 1
            )
            UPDATE import_row r SET outcome = 'REJECTED', error_code = 'MOVEMENT_CONFLICT',
                error_message = 'Aynı hareket kimliği birden fazla farklı içerikle bildirildi.'
            FROM conflicting c
            WHERE r.import_id = :id AND r.outcome = 'STAGED'
              AND r.merchant_id = c.merchant_id AND r.external_id = c.external_id
              AND NOT EXISTS (SELECT 1 FROM movement m JOIN source_import i ON i.id = :id
                WHERE m.source = i.source AND m.merchant_id = r.merchant_id AND m.external_id = r.external_id)
            """).param("id", id).update();

        sql.sql("""
            UPDATE import_row r
            SET outcome = 'REJECTED', error_code = 'MOVEMENT_CONFLICT',
                error_message = 'Aynı hareket kimliğinin kaydedilmiş içeriği farklı.'
            FROM source_import i JOIN movement m ON m.source = i.source
            WHERE i.id = :id AND r.import_id = i.id AND r.outcome = 'STAGED'
                AND r.merchant_id = m.merchant_id AND r.external_id = m.external_id
                AND r.material_hash <> m.material_hash
            """).param("id", id).update();

        boolean invalid = sql.sql("""
            SELECT EXISTS (SELECT 1 FROM import_row WHERE import_id = :id AND outcome = 'REJECTED')
            """).param("id", id).query(Boolean.class).single();
        if (invalid) {
            updateCounts(id);
            return;
        }

        sql.sql("""
            INSERT INTO movement(source, merchant_id, external_id, material_hash, first_import_id, first_line_number)
            SELECT DISTINCT ON (r.merchant_id, r.external_id)
                i.source, r.merchant_id, r.external_id, r.material_hash, r.import_id, r.line_number
            FROM import_row r JOIN source_import i ON i.id = r.import_id
            WHERE r.import_id = :id AND r.outcome = 'STAGED'
            ORDER BY r.merchant_id, r.external_id, r.line_number
            ON CONFLICT (source, merchant_id, external_id) DO NOTHING
            """).param("id", id).update();

        sql.sql("""
            UPDATE import_row r
            SET movement_id = m.id,
                outcome = CASE WHEN r.material_hash <> m.material_hash THEN 'REJECTED'
                    WHEN r.import_id = m.first_import_id AND r.line_number = m.first_line_number THEN 'ACCEPTED'
                    ELSE 'DUPLICATE' END,
                error_code = CASE WHEN r.material_hash <> m.material_hash THEN 'MOVEMENT_CONFLICT' END,
                error_message = CASE WHEN r.material_hash <> m.material_hash
                    THEN 'Aynı hareket kimliğinin kaydedilmiş içeriği farklı.' END
            FROM source_import i JOIN movement m ON m.source = i.source
            WHERE i.id = :id AND r.import_id = i.id AND r.outcome = 'STAGED'
                AND r.merchant_id = m.merchant_id AND r.external_id = m.external_id
            """).param("id", id).update();

        updateCounts(id);
    }

    private void validateReport(UUID id) {
        sql.sql("""
            UPDATE import_row r SET outcome = 'REJECTED', error_code = 'REPORT_DATE_MISMATCH',
                error_message = 'Satırın yerel tarihi, raporun seçilen tarihiyle uyuşmuyor.'
            FROM source_import i
            WHERE i.id = :id AND r.import_id = i.id AND r.outcome = 'STAGED'
              AND (i.source = 'POS' OR r.kind = 'PAYOUT')
              AND (r.occurred_at AT TIME ZONE 'Europe/Istanbul')::date <> i.report_date
            """).param("id", id).update();

        sql.sql("""
            WITH report AS (
                SELECT i.source, COUNT(r.line_number) total,
                  COUNT(*) FILTER (WHERE r.kind = 'PAYOUT' AND r.outcome = 'STAGED') summaries,
                  COUNT(DISTINCT r.payout_id) FILTER (WHERE r.outcome = 'STAGED') payout_count,
                  MAX(r.line_number) final_line,
                  MAX(r.line_number) FILTER (WHERE r.kind = 'PAYOUT' AND r.outcome = 'STAGED') summary_line
                FROM source_import i LEFT JOIN import_row r ON i.id = r.import_id
                WHERE i.id = :id GROUP BY i.source
            )
            INSERT INTO import_row(import_id,line_number,outcome,error_code,error_message)
            SELECT :id,1,'REJECTED','INCOMPLETE_REPORT',
                CASE WHEN total = 0 THEN 'Dosyada en az bir veri satırı bulunmalı.'
                     ELSE 'Sağlayıcı dosyası tek bir ödeme grubuna ait olmalı ve geçerli PAYOUT özeti son satırda bulunmalı.' END
            FROM report WHERE total = 0 OR (source = 'PROVIDER' AND
                (summaries <> 1 OR payout_count <> 1 OR final_line <> summary_line))
            ON CONFLICT (import_id,line_number) DO NOTHING
            """).param("id", id).update();
    }

    private void updateCounts(UUID id) {
        sql.sql("""
            UPDATE source_import i SET total_rows = stats.total_rows, accepted_rows = stats.accepted_rows,
                rejected_rows = stats.rejected_rows, duplicate_rows = stats.duplicate_rows
            FROM (
                SELECT count(*) total_rows, count(*) FILTER (WHERE outcome = 'ACCEPTED') accepted_rows,
                    count(*) FILTER (WHERE outcome = 'REJECTED') rejected_rows,
                    count(*) FILTER (WHERE outcome = 'DUPLICATE') duplicate_rows
                FROM import_row WHERE import_id = :id
            ) stats WHERE i.id = :id
            """).param("id", id).update();
    }
}
