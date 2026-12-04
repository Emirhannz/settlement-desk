package com.settlementdesk.reconciliation;

import jakarta.persistence.EntityManager;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

@Service
public class CaseService {
    private static final String SQL = """
        SELECT c.id, c.run_id, m.branch, m.reference, m.reason, c.status, c.version,
            m.expected_minor::text AS expected_minor, m.reported_minor::text AS reported_minor,
            m.difference_minor::text AS difference_minor
        FROM review_case c JOIN reconciliation_result m ON m.run_id = c.run_id AND c.item_key = m.item_key
        """;
    private final JdbcClient sql;
    private final EntityManager entities;

    public CaseService(JdbcClient sql, EntityManager entities) {
        this.sql = sql;
        this.entities = entities;
    }

    public List<CaseView> list(UUID runId, String status, String branch, int limit, int offset) {
        var projection = new StringBuilder(SQL).append(" WHERE 1 = 1");
        if (runId != null) {
            projection.append("""
                 AND EXISTS (
                    SELECT 1 FROM reconciliation_result r JOIN reconciliation_run x ON x.id = r.run_id
                    WHERE r.run_id = :runId AND r.item_key = c.item_key AND x.business_date = c.business_date)
                """);
        }
        if (status != null) {
            projection.append(" AND c.status = :status");
        }
        if (branch != null) {
            projection.append(" AND m.branch = :branch");
        }

        var query = sql.sql(projection.append(" ORDER BY c.business_date DESC,c.id LIMIT :limit OFFSET :offset").toString())
            .param("limit", limit).param("offset", offset);
        if (runId != null) {
            query.param("runId", runId);
        }
        if (status != null) {
            query.param("status", status);
        }
        if (branch != null) {
            query.param("branch", branch);
        }
        return query.query((result, index) -> map(result, List.of(), List.of())).list();
    }

    public CaseView get(UUID id) {
        var evidence = sql.sql("""
            SELECT DISTINCT i.source,i.filename,r.line_number,r.reference,r.amount_minor::text AS amount_minor,r.payout_id
            FROM review_case c
            JOIN reconciliation_run x ON x.business_date = c.business_date AND x.published_at IS NOT NULL
            JOIN result_evidence e ON e.run_id = x.id AND e.item_key = c.item_key
            JOIN import_row r ON r.import_id = e.import_id AND r.line_number = e.line_number
            JOIN source_import i ON i.id = r.import_id
            WHERE c.id = :id
            ORDER BY source,filename,line_number
            LIMIT 100
            """).param("id", id).query(Evidence.class).list();
        var history = sql.sql("""
            SELECT status,actor,reason,created_at FROM case_event
            WHERE case_id = :id ORDER BY id
            """).param("id", id).query(Event.class).list();
        return sql.sql(SQL + " WHERE c.id = :id").param("id", id)
            .query((result, index) -> map(result, evidence, history)).single();
    }

    @Transactional
    public CaseView decide(UUID id, long version, Decision decision, String actor) {
        if (decision == null || !"CLOSE".equals(decision.decision()) || decision.reason() == null
            || decision.reason().trim().length() < 3 || decision.reason().length() > 500) {
            throw new IllegalArgumentException("Kapatma kararı için üç ila 500 karakterlik bir gerekçe yazın.");
        }
        CaseRecord record = entities.find(CaseRecord.class, id);
        if (record == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Vaka bulunamadı.");
        }
        if (record.version() != version) {
            throw new ResponseStatusException(HttpStatus.PRECONDITION_FAILED, "Vaka değişti. Sayfayı yenileyin.");
        }
        if ("CLOSED".equals(record.status())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Vaka zaten kapalı.");
        }

        record.close();
        entities.flush();
        sql.sql("""
            INSERT INTO case_event(case_id,status,actor,reason) VALUES (:id,'CLOSED',:actor,:reason)
            """).param("id", id).param("actor", actor).param("reason", decision.reason().trim()).update();
        return get(id);
    }

    private CaseView map(java.sql.ResultSet result, List<Evidence> evidence, List<Event> history)
            throws java.sql.SQLException {
        return new CaseView(result.getObject("id", UUID.class), result.getObject("run_id", UUID.class),
            result.getString("branch"), result.getString("reference"), result.getString("reason"),
            result.getString("status"), result.getLong("version"), result.getString("expected_minor"),
            result.getString("reported_minor"), result.getString("difference_minor"), evidence, history);
    }

    public record CaseView(UUID id, UUID runId, String branch, String reference, String reason, String status,
                           long version, String expectedMinor, String reportedMinor, String differenceMinor,
                           List<Evidence> sourceEvidence, List<Event> history) {}
    public record Evidence(String source, String filename, int lineNumber, String reference,
                           String amountMinor, String payoutId) {}
    public record Event(String status, String actor, String reason, OffsetDateTime createdAt) {}
    public record Decision(String decision, String reason) {}
}
