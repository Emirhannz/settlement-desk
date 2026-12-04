package com.settlementdesk.ingestion;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

@Service
public class ImportService {
    private static final String PROJECTION = """
        SELECT i.id, i.source, i.report_date, i.filename, i.origin, w.status, i.total_rows, i.accepted_rows,
               i.rejected_rows, i.duplicate_rows, w.created_at, w.error
        FROM source_import i JOIN work_item w USING (id)
        """;
    private final JdbcClient sql;
    private final RawFileStore files;
    private final TransactionTemplate tx;

    public ImportService(JdbcClient sql, RawFileStore files, PlatformTransactionManager transactionManager) {
        this.sql = sql;
        this.files = files;
        this.tx = new TransactionTemplate(transactionManager);
    }

    public Submission upload(String source, LocalDate reportDate, MultipartFile file) throws IOException {
        if (!"POS".equals(source) && !"PROVIDER".equals(source)) {
            throw new IllegalArgumentException("Dosya kaynağı POS veya PROVIDER olmalı.");
        }
        if (file.isEmpty() || file.getSize() > 50L * 1024 * 1024) {
            throw new IllegalArgumentException("CSV boş olamaz ve 50 MB sınırını aşamaz.");
        }
        String filename = filename(file.getOriginalFilename());
        UUID newId = UUID.randomUUID();
        String hash = files.store(newId, source, file);
        return finish(newId, source, reportDate, filename, hash, "CSV");
    }

    public Submission fromSoap(LocalDate reportDate, String filename, byte[] csv) throws IOException {
        UUID id = UUID.randomUUID();
        String hash = files.store(id, CsvContract.PROVIDER_HEADER, new java.io.ByteArrayInputStream(csv));
        return finish(id, "PROVIDER", reportDate, filename, hash, "SOAP");
    }

    private Submission finish(UUID id, String source, LocalDate date, String filename, String hash, String origin)
            throws IOException {
        ImportView view = tx.execute(ignored -> register(id, source, date, filename, hash, origin));
        boolean reused = !id.equals(java.util.Objects.requireNonNull(view).id());
        if (reused) {
            files.discard(id);
        }
        return new Submission(view, reused);
    }

    private ImportView register(UUID id, String source, LocalDate date, String filename, String hash, String origin) {
        String scope = "import|" + source + "|" + date + "|" + hash;
        sql.sql("SELECT pg_advisory_xact_lock(hashtextextended(:scope, 0))")
            .param("scope", scope).query((rs, row) -> 1).single();
        var existing = sql.sql(PROJECTION + """
                WHERE i.source = :source AND i.report_date = :reportDate AND i.content_hash = :hash
                """).param("source", source).param("reportDate", date).param("hash", hash)
            .query(ImportView.class).optional();
        if (existing.isPresent()) {
            return existing.get();
        }
        sql.sql("INSERT INTO work_item(id, kind, status) VALUES (:id, 'IMPORT', 'QUEUED')")
            .param("id", id).update();
        sql.sql("""
            INSERT INTO source_import(id, source, report_date, filename, content_hash, origin)
            VALUES (:id, :source, :reportDate, :filename, :hash, :origin)
            """).param("id", id).param("source", source).param("reportDate", date)
            .param("filename", filename).param("hash", hash).param("origin", origin).update();
        return get(id);
    }

    private String filename(String original) {
        if (original == null || original.isBlank()) {
            return "report.csv";
        }
        String normalized = original.replace('\\', '/');
        String name = normalized.substring(normalized.lastIndexOf('/') + 1)
            .replaceAll("[\\p{Cntrl}]", "");
        return name.length() > 180 ? name.substring(0, 180) : name;
    }

    public ImportView get(UUID id) {
        return sql.sql(PROJECTION + " WHERE i.id = :id").param("id", id)
            .query(ImportView.class).single();
    }

    public List<ImportView> list(int limit, int offset) {
        return sql.sql(PROJECTION + " ORDER BY w.created_at DESC, i.id DESC LIMIT :limit OFFSET :offset")
            .param("limit", limit).param("offset", offset).query(ImportView.class).list();
    }

    public List<RowError> errors(UUID id, int limit, int offset) {
        get(id);
        return sql.sql("""
            SELECT line_number, error_code AS code, error_message AS message FROM import_row
            WHERE import_id = :id AND outcome = 'REJECTED'
            ORDER BY line_number LIMIT :limit OFFSET :offset
            """).param("id", id).param("limit", limit).param("offset", offset).query(RowError.class).list();
    }

    public record ImportView(UUID id, String source, LocalDate reportDate, String filename, String origin, String status,
                             int totalRows, int acceptedRows, int rejectedRows, int duplicateRows,
                             OffsetDateTime createdAt, String error) { }

    public record Submission(ImportView view, boolean reused) {}

    public record RowError(int lineNumber, String code, String message) { }
}
