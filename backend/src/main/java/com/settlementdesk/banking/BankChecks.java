package com.settlementdesk.banking;

import com.settlementdesk.ingestion.CsvContract;
import com.settlementdesk.telemetry.WorkTracing;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

@Service
public class BankChecks {
    private static final String RUN = """
        SELECT b.id, b.provider_import_id, b.payout_reference, b.payout_date, b.provider_line,
            b.reported_minor::text AS reported_minor, b.bank_minor::text AS bank_minor,
            (b.reported_minor - b.bank_minor)::text AS difference_minor, b.outcome, w.status, w.error,
            b.published_at, i.filename AS provider_filename
        FROM bank_run b JOIN work_item w USING(id) JOIN source_import i ON i.id = b.provider_import_id
        """;
    private static final String CASES = """
        SELECT c.id,c.payout_reference,c.run_id,c.status,c.version,b.outcome
        FROM bank_case c JOIN bank_run b ON b.id = c.run_id
        """;
    private final JdbcClient sql;
    private final BankStatements statements;

    public BankChecks(JdbcClient sql, BankStatements statements) {
        this.sql = sql;
        this.statements = statements;
    }

    @Transactional
    public RunView start(UUID providerImportId, List<UUID> statementIds) {
        if (providerImportId == null || statementIds == null || statementIds.size() > 15
                || statementIds.stream().anyMatch(java.util.Objects::isNull)
                || new HashSet<>(statementIds).size() != statementIds.size()) {
            throw new IllegalArgumentException("Bir sağlayıcı raporu ve en fazla 15 farklı banka ekstresi seçin.");
        }
        var payouts = sql.sql("""
            SELECT DISTINCT ON (p.movement_id) p.payout_id AS reference,i.report_date AS payout_date,
                p.line_number,p.amount_minor
            FROM source_import i JOIN work_item w ON w.id = i.id
            JOIN import_row p ON p.import_id = i.id
            WHERE i.id = :id AND i.source = 'PROVIDER' AND i.rejected_rows = 0 AND w.status = 'COMPLETED'
              AND p.kind = 'PAYOUT' AND p.currency = 'TRY' AND p.outcome IN ('ACCEPTED','DUPLICATE')
            ORDER BY p.movement_id,p.line_number LIMIT 2
            """).param("id", providerImportId).query(Payout.class).list();
        if (payouts.size() != 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                "Tek hakediş kapanışı içeren, doğrulanmış bir sağlayıcı raporu seçin.");
        }
        var payout = payouts.getFirst();
        var uniqueDates = new HashSet<LocalDate>();
        for (var bankId : statementIds) {
            var bank = statements.get(bankId);
            if (!"COMPLETED".equals(bank.status()) || bank.entryCount() == null
                    || bank.statementDate().isBefore(payout.payoutDate())
                    || bank.statementDate().isAfter(payout.payoutDate().plusDays(14))
                    || !uniqueDates.add(bank.statementDate())) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Hakediş gününden başlayarak 15 günlük aralıktan gün başına bir geçerli banka ekstresi seçin.");
            }
        }
        String manifest = CsvContract.hash("BANK_V1|" + providerImportId + "|" + statementIds.stream().sorted().toList());
        sql.sql("SELECT pg_advisory_xact_lock(hashtextextended(:key, 0))")
            .param("key", "bank-run:" + manifest).query((rs, n) -> 1).single();
        var same = sql.sql("SELECT id FROM bank_run WHERE manifest = :manifest").param("manifest", manifest)
            .query(UUID.class).optional();
        if (same.isPresent()) return get(same.get());
        UUID id = UUID.randomUUID();
        sql.sql("""
                INSERT INTO work_item(id, kind, status, traceparent) VALUES (:id, 'BANK_RECONCILIATION', 'QUEUED', :trace)
                """).param("id", id).param("trace", WorkTracing.currentTraceparent(), java.sql.Types.VARCHAR).update();
        sql.sql("""
            INSERT INTO bank_run(id,provider_import_id,manifest,payout_reference,payout_date,provider_line,reported_minor)
            VALUES (:id,:provider,:manifest,:reference,:date,:line,:amount)
            """).param("id", id).param("provider", providerImportId).param("manifest", manifest)
            .param("reference", payout.reference()).param("date", payout.payoutDate()).param("line", payout.lineNumber())
            .param("amount", payout.amountMinor()).update();
        for (UUID bankId : statementIds) {
            sql.sql("INSERT INTO bank_run_import(run_id,import_id) VALUES (:run,:statement)")
                .param("run", id).param("statement", bankId).update();
        }
        return get(id);
    }

    public void process(UUID id) {
        var run = get(id);
        if (run.publishedAt() != null) return;
        var evidence = evidence(id, false);
        var candidates = evidence.stream().collect(java.util.stream.Collectors.toMap(
            Evidence::entryId, row -> row, (first, second) -> first));
        LocalDate due = run.payoutDate().plusDays(1);
        long covered = sql.sql("""
            SELECT count(DISTINCT i.statement_date) FROM bank_run_import r JOIN bank_import i ON i.id = r.import_id
            WHERE r.run_id = :id AND i.statement_date BETWEEN :date AND :due
            """).param("id", id).param("date", run.payoutDate()).param("due", due).query(Long.class).single();
        Long amount = null;
        String outcome;
        if (candidates.size() > 1) {
            outcome = "AMBIGUOUS";
        } else if (candidates.isEmpty()) {
            if (covered == 2) {
                evidence(id, true).forEach(row -> candidates.putIfAbsent(row.entryId(), row));
                outcome = candidates.isEmpty() ? "MISSING" : "UNRESOLVED_REFERENCE";
            } else {
                outcome = "WAITING";
            }
        } else {
            var item = candidates.values().iterator().next();
            amount = Long.parseLong(item.amountMinor());
            outcome = amount != Long.parseLong(run.reportedMinor()) ? "MISMATCH"
                : item.bookedDate().isAfter(due) ? "VERIFIED_LATE" : "VERIFIED";
        }
        sql.sql("""
            UPDATE bank_run SET bank_minor = :amount, outcome = :outcome, published_at = clock_timestamp()
            WHERE id = :id
            """).param("id", id).param("amount", amount, java.sql.Types.BIGINT).param("outcome", outcome).update();

        if ("WAITING".equals(outcome)) return;
        String fingerprint = CsvContract.hash(outcome + "|" + run.reportedMinor() + "|" + candidates.keySet().stream().sorted().toList());
        boolean verified = outcome.startsWith("VERIFIED");
        sql.sql("SELECT pg_advisory_xact_lock(hashtextextended(:key, 0))")
            .param("key", "bank-case:" + BankCsv.ACCOUNT + ":" + run.payoutReference()).query((rs, n) -> 1).single();
        var previous = sql.sql("""
            SELECT c.id,c.fingerprint,c.run_id
            FROM bank_case c WHERE c.account_code = :account AND c.payout_reference = :ref FOR UPDATE
            """).param("account", BankCsv.ACCOUNT).param("ref", run.payoutReference()).query(PriorCase.class).optional();
        if (previous.isPresent() && previous.get().fingerprint().equals(fingerprint)) return;
        if (previous.isEmpty() && verified) return;
        if (previous.isPresent() && sql.sql("""
            SELECT (a.created_at,a.id) > (b.created_at,b.id) FROM work_item a, work_item b
            WHERE a.id = :prior AND b.id = :current
            """).param("prior", previous.get().runId()).param("current", id).query(Boolean.class).single()) return;

        UUID caseId = previous.map(PriorCase::id).orElseGet(UUID::randomUUID);
        String status = verified ? "EVIDENCE_FOUND" : "OPEN";
        sql.sql("""
            INSERT INTO bank_case(id,payout_reference,account_code,run_id,status,fingerprint)
            VALUES (:id,:ref,:account,:run,:status,:fingerprint)
            ON CONFLICT (account_code,payout_reference) DO UPDATE SET run_id = EXCLUDED.run_id,
                status = EXCLUDED.status, fingerprint = EXCLUDED.fingerprint, version = bank_case.version + 1
            """).param("id", caseId).param("ref", run.payoutReference()).param("account", BankCsv.ACCOUNT)
            .param("run", id).param("status", status).param("fingerprint", fingerprint).update();
        event(caseId, id, "system", status, "Banka kontrolü: " + outcome);
    }

    public RunView get(UUID id) {
        return sql.sql(RUN + " WHERE b.id = :id").param("id", id).query(RunView.class).single();
    }

    public List<RunView> runs(int limit, int offset) {
        return sql.sql(RUN + " ORDER BY w.created_at DESC, b.id DESC LIMIT :limit OFFSET :offset")
            .param("limit", limit).param("offset", offset).query(RunView.class).list();
    }

    public List<StatementScope> scope(UUID id) {
        return sql.sql("""
            SELECT b.id,b.statement_date,b.filename,b.origin
            FROM bank_run_import r JOIN bank_import b ON b.id = r.import_id
            WHERE r.run_id = :id ORDER BY b.statement_date
            """).param("id", id).query(StatementScope.class).list();
    }

    public List<Evidence> evidence(UUID id) {
        return evidence(id, null);
    }

    private List<Evidence> evidence(UUID id, Boolean unresolved) {
        return sql.sql("""
            SELECT b.filename,b.origin,r.line_number,e.entry_id,e.payout_reference,e.booked_date,
                e.amount_minor::text AS amount_minor
            FROM bank_run b_run JOIN bank_run_import scope ON scope.run_id = b_run.id
            JOIN bank_import b ON b.id = scope.import_id
            JOIN bank_import_entry r ON r.import_id = b.id
            JOIN bank_entry e ON e.account_code = r.account_code AND e.entry_id = r.entry_id
            WHERE b_run.id = :id AND e.account_code = :account AND e.direction = 'CREDIT'
              AND e.currency = 'TRY'
              AND CASE WHEN COALESCE(:unresolved, b_run.outcome = 'UNRESOLVED_REFERENCE', false)
                    THEN e.payout_reference IS NULL AND e.amount_minor = b_run.reported_minor
                    ELSE e.payout_reference = b_run.payout_reference END
            ORDER BY e.booked_date,b.id,r.line_number
            """).param("id", id).param("account", BankCsv.ACCOUNT)
            .param("unresolved", unresolved, java.sql.Types.BOOLEAN).query(Evidence.class).list();
    }

    public List<CaseView> cases(int limit, int offset) {
        return sql.sql(CASES + " ORDER BY b.payout_date DESC, c.id LIMIT :limit OFFSET :offset")
            .param("limit", limit).param("offset", offset).query(CaseView.class).list();
    }

    public CaseDetail caseDetail(UUID id) {
        var item = sql.sql(CASES + " WHERE c.id = :id").param("id", id).query(CaseView.class).single();
        var history = sql.sql("""
            SELECT run_id,actor,status,reason,created_at FROM bank_case_event WHERE case_id = :id ORDER BY id
            """).param("id", id).query(EventView.class).list();
        return new CaseDetail(item, get(item.runId()), evidence(item.runId()), history);
    }

    @Transactional
    public CaseDetail close(UUID id, long version, String reason, String actor) {
        if (reason == null || reason.isBlank() || reason.strip().length() > 1000) {
            throw new IllegalArgumentException("1–1000 karakterlik bir gerekçe girin.");
        }
        UUID runId = sql.sql("""
            UPDATE bank_case SET status = 'CLOSED', version = version + 1
            WHERE id = :id AND version = :version AND status <> 'CLOSED' RETURNING run_id
            """).param("id", id).param("version", version).query(UUID.class).optional()
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.PRECONDITION_FAILED, "Vaka değişti. Sayfayı yenileyin."));
        event(id, runId, actor, "CLOSED", reason.strip());
        return caseDetail(id);
    }

    private void event(UUID id, UUID runId, String actor, String status, String reason) {
        sql.sql("""
            INSERT INTO bank_case_event(case_id,run_id,actor,status,reason) VALUES (:id,:run,:actor,:status,:reason)
            """).param("id", id).param("run", runId).param("actor", actor).param("status", status).param("reason", reason).update();
    }

    record Payout(String reference, LocalDate payoutDate, int lineNumber, long amountMinor) {}
    record PriorCase(UUID id, String fingerprint, UUID runId) {}
    public record RunView(UUID id, UUID providerImportId, String payoutReference, LocalDate payoutDate,
                          int providerLine, String reportedMinor, String bankMinor, String differenceMinor, String outcome,
                          String status, String error, OffsetDateTime publishedAt, String providerFilename) {}
    public record StatementScope(UUID id, LocalDate statementDate, String filename, String origin) {}
    public record Evidence(String filename, String origin, int lineNumber, String entryId, String payoutReference,
                           LocalDate bookedDate, String amountMinor) {}
    public record CaseView(UUID id, String payoutReference, UUID runId, String status, long version, String outcome) {}
    public record EventView(UUID runId, String actor, String status, String reason, OffsetDateTime createdAt) {}
    public record CaseDetail(CaseView item, RunView run, List<Evidence> evidence, List<EventView> history) {}
}
