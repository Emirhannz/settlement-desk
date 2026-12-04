package com.settlementdesk.reconciliation;

import com.settlementdesk.ingestion.CsvContract;
import com.settlementdesk.ingestion.ImportService;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

@Service
public class RunService {
    private static final String PROJECTION = """
        SELECT r.id, r.business_date, w.status, r.pos_import_id, w.created_at,
           r.expected_minor::text AS expected_minor, r.reported_minor::text AS reported_minor,
           r.difference_minor::text AS difference_minor, r.matched_count, r.case_count, w.error,
           ARRAY(SELECT rp.import_id FROM run_provider rp
                 JOIN source_import i ON i.id = rp.import_id
                 WHERE rp.run_id = r.id ORDER BY i.report_date, rp.import_id) AS provider_ids
        FROM reconciliation_run r JOIN work_item w USING (id)
        """;

    private final JdbcClient sql;
    private final ImportService imports;

    public RunService(JdbcClient sql, ImportService imports) {
        this.sql = sql;
        this.imports = imports;
    }

    @Transactional
    public RunView create(RunRequest request) {
        if (request == null || request.businessDate() == null || request.posImportId() == null
            || request.providerImportIds() == null || request.providerImportIds().isEmpty()
            || request.providerImportIds().contains(null) || request.providerImportIds().size() > 14) {
            throw new IllegalArgumentException("Bir kasa raporu ve bir ila 14 sağlayıcı raporu seçin.");
        }
        LocalDate date = request.businessDate();
        List<UUID> providers = request.providerImportIds().stream().sorted().distinct().toList();
        if (providers.size() != request.providerImportIds().size()) {
            throw new IllegalArgumentException("Bir sağlayıcı dosyasını yalnızca bir kez seçin.");
        }
        var pos = imports.get(request.posImportId());
        validateReport(pos, "POS");
        if (!date.equals(pos.reportDate())) {
            throw new IllegalArgumentException("Kasa dosyasının tarihi iş günüyle aynı olmalı.");
        }
        var reports = providers.stream().map(imports::get).toList();
        var dates = reports.stream().map(ImportService.ImportView::reportDate).distinct().sorted().toList();
        if (dates.size() != reports.size() || !dates.getFirst().equals(date.plusDays(1))
            || dates.getLast().isAfter(date.plusDays(14))) {
            throw new IllegalArgumentException("Beklenen ödeme gününün raporunu ve varsa sonraki raporları seçin. Her gün için tek rapor gerekir.");
        }
        reports.forEach(report -> validateReport(report, "PROVIDER"));

        String manifest = CsvContract.hash("v1|" + date + "|" + pos.id() + "|" + providers);
        sql.sql("SELECT pg_advisory_xact_lock(hashtextextended(:key, 1))")
            .param("key", manifest).query((rs, row) -> 1).single();
        var existing = sql.sql("SELECT id FROM reconciliation_run WHERE manifest_hash = :hash")
            .param("hash", manifest).query(UUID.class).optional();
        if (existing.isPresent()) {
            return get(existing.get());
        }

        UUID id = UUID.randomUUID();
        sql.sql("INSERT INTO work_item(id,kind,status) VALUES (:id,'RECONCILIATION','QUEUED')")
            .param("id", id).update();
        sql.sql("""
            INSERT INTO reconciliation_run(id,business_date,pos_import_id,manifest_hash)
            VALUES (:id,:date,:pos,:hash)
            """).param("id", id).param("date", date).param("pos", pos.id()).param("hash", manifest).update();
        for (UUID provider : providers) {
            sql.sql("INSERT INTO run_provider(run_id, import_id) VALUES (:run, :provider)")
                .param("run", id).param("provider", provider).update();
        }
        return get(id);
    }

    private static void validateReport(ImportService.ImportView report, String source) {
        if (!report.source().equals(source) || !report.status().equals("COMPLETED")
            || report.totalRows() == 0 || report.rejectedRows() > 0) {
            throw new IllegalArgumentException("Doğru kaynaktan, tamamlanmış ve geçersiz satır içermeyen rapor seçin.");
        }
    }

    public RunView get(UUID id) {
        return sql.sql(PROJECTION + " WHERE r.id = :id").param("id", id)
            .query(this::map).single();
    }

    public List<RunView> list(int limit, int offset) {
        return sql.sql(PROJECTION + " ORDER BY w.created_at DESC, w.id DESC LIMIT :limit OFFSET :offset")
            .param("limit", limit).param("offset", offset).query(this::map).list();
    }

    private RunView map(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
        var values = (Object[]) rs.getArray("provider_ids").getArray();
        var ids = Arrays.stream(values).map(value -> UUID.fromString(value.toString())).toList();
        return new RunView(rs.getObject("id", UUID.class), rs.getObject("business_date", LocalDate.class),
            rs.getString("status"), rs.getObject("pos_import_id", UUID.class), ids,
            rs.getObject("created_at", OffsetDateTime.class), rs.getString("expected_minor"),
            rs.getString("reported_minor"), rs.getString("difference_minor"), rs.getInt("matched_count"),
            rs.getInt("case_count"), rs.getString("error"));
    }

    public record RunRequest(LocalDate businessDate, UUID posImportId, List<UUID> providerImportIds) {}
    public record RunView(UUID id, LocalDate businessDate, String status, UUID posImportId,
                          List<UUID> providerImportIds, OffsetDateTime createdAt, String expectedMinor,
                          String reportedMinor, String differenceMinor, int matchedCount, int caseCount, String error) {}
}
