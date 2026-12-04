package com.settlementdesk.banking;

import com.settlementdesk.ingestion.RawFileStore;
import com.settlementdesk.telemetry.WorkTracing;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Service
public class BankStatements {
    private static final String SELECT = """
        SELECT b.id, b.statement_date, b.account_code, b.filename, b.origin, w.status, b.entry_count,
            b.validation_error, w.error FROM bank_import b JOIN work_item w USING(id)
        """;
    private final JdbcClient sql;
    private final NamedParameterJdbcTemplate batches;
    private final RawFileStore files;
    private final TransactionTemplate tx;
    private final Camt053 camt;

    public BankStatements(JdbcClient sql, NamedParameterJdbcTemplate batches, RawFileStore files,
                          PlatformTransactionManager transactionManager, Camt053 camt) {
        this.sql = sql;
        this.batches = batches;
        this.files = files;
        this.camt = camt;
        this.tx = new TransactionTemplate(transactionManager);
    }

    public Submission upload(LocalDate date, MultipartFile file, String format) throws IOException {
        if (file.isEmpty() || file.getSize() > BankCsv.MAX_BYTES) {
            throw new IllegalArgumentException("Banka ekstresi boş olamaz ve 2 MiB sınırını aşamaz.");
        }
        if (!"CSV".equals(format) && !"CAMT053".equals(format)) {
            throw new IllegalArgumentException("Banka ekstresi biçimi CSV veya CAMT053 olmalı.");
        }
        try (var stream = file.getInputStream()) {
            return register(date, format, filename(file.getOriginalFilename(), format), stream);
        }
    }

    private String filename(String original, String format) {
        String fallback = "CAMT053".equals(format) ? "bank-camt053.xml" : "bank.csv";
        if (original == null || original.isBlank()) return fallback;
        String normalized = original.replace('\\', '/');
        String name = normalized.substring(normalized.lastIndexOf('/') + 1)
            .replaceAll("[\\p{Cntrl}]", "");
        return name.isBlank() ? fallback : name.substring(0, Math.min(name.length(), 180));
    }

    public Submission fromRest(LocalDate date, List<BankCsv.ExternalEntry> entries) throws IOException {
        return register(date, "REST", "bank-rest-" + date + ".csv", new ByteArrayInputStream(BankCsv.encode(date, entries)));
    }

    private Submission register(LocalDate date, String origin, String filename, InputStream stream) throws IOException {
        UUID id = UUID.randomUUID();
        boolean xml = "CAMT053".equals(origin);
        String hash = xml ? files.storeCamt(id, stream) : files.store(id, BankCsv.HEADER, stream);
        View view = Objects.requireNonNull(tx.execute(ignored -> {
            sql.sql("SELECT pg_advisory_xact_lock(hashtextextended(:key, 0))")
                .param("key", "bank:" + date + ":" + hash).query((rs, n) -> 1).single();
            var previous = sql.sql(SELECT + """
                WHERE b.account_code = :account AND b.statement_date = :date AND b.content_hash = :hash
                """).param("account", BankCsv.ACCOUNT).param("date", date).param("hash", hash)
                .query(View.class).optional();
            if (previous.isPresent()) return previous.get();
            sql.sql("""
                INSERT INTO work_item(id, kind, status, traceparent) VALUES (:id, 'BANK_IMPORT', 'QUEUED', :trace)
                """).param("id", id).param("trace", WorkTracing.currentTraceparent(), java.sql.Types.VARCHAR).update();
            sql.sql("""
                INSERT INTO bank_import(id,statement_date,account_code,filename,origin,content_hash)
                VALUES (:id,:date,:account,:filename,:origin,:hash)
                """).param("id", id).param("date", date).param("account", BankCsv.ACCOUNT)
                .param("filename", filename).param("origin", origin).param("hash", hash).update();
            return get(id);
        }));
        boolean reused = !id.equals(view.id());
        if (reused) Files.deleteIfExists(xml ? files.resolveCamt(id) : files.resolve(id));
        return new Submission(view, reused);
    }

    public void process(UUID id) throws IOException {
        View statement = get(id);
        if (statement.entryCount() != null || statement.validationError() != null) return;
        List<BankCsv.Entry> entries;
        try {
            entries = readEntries(statement);
        } catch (java.time.DateTimeException | ArithmeticException e) {
            reject(id, "Ekstre tarihi veya toplamı desteklenen sınırlar dışında.");
            return;
        } catch (java.nio.charset.CharacterCodingException e) {
            reject(id, "Banka ekstresi UTF-8 biçiminde olmalı.");
            return;
        } catch (IllegalArgumentException e) {
            reject(id, e.getMessage());
            return;
        }
        sql.sql("SELECT pg_advisory_xact_lock(hashtextextended(:key, 0))")
            .param("key", "bank-entries:" + BankCsv.ACCOUNT).query((rs, n) -> 1).single();
        if (conflicts(entries)) {
            reject(id, "Aynı banka hareket kimliği farklı içerikle bildirilmiş. Ekstre ayrıldı.");
            return;
        }
        var rows = entries.stream().map(row -> new MapSqlParameterSource()
            .addValue("account", BankCsv.ACCOUNT).addValue("id", id).addValue("entry", row.entryId())
            .addValue("reference", row.payoutReference(), java.sql.Types.VARCHAR).addValue("date", row.bookedDate())
            .addValue("direction", row.direction()).addValue("amount", row.amountMinor())
            .addValue("line", row.lineNumber())).toArray(MapSqlParameterSource[]::new);
        if (rows.length > 0) {
            batches.batchUpdate("""
                INSERT INTO bank_entry(account_code,entry_id,payout_reference,booked_date,direction,amount_minor,currency)
                VALUES (:account,:entry,:reference,:date,:direction,:amount,'TRY')
                ON CONFLICT (account_code,entry_id) DO NOTHING
                """, rows);
            batches.batchUpdate("""
                INSERT INTO bank_import_entry(import_id,line_number,account_code,entry_id)
                VALUES (:id,:line,:account,:entry)
                """, rows);
        }
        sql.sql("UPDATE bank_import SET entry_count = :count WHERE id = :id")
            .param("count", entries.size()).param("id", id).update();
    }

    private List<BankCsv.Entry> readEntries(View statement) throws IOException {
        if ("CAMT053".equals(statement.origin())) {
            try (var input = Files.newInputStream(files.resolveCamt(statement.id()))) {
                return camt.read(input, statement.statementDate());
            }
        }
        try (var reader = Files.newBufferedReader(files.resolve(statement.id()))) {
            return BankCsv.read(reader, statement.statementDate());
        }
    }

    private boolean conflicts(List<BankCsv.Entry> entries) {
        if (entries.isEmpty()) return false;
        var byId = entries.stream().collect(java.util.stream.Collectors.toMap(BankCsv.Entry::entryId, entry -> entry));
        var stored = sql.sql("""
            SELECT entry_id,payout_reference,booked_date,direction,amount_minor FROM bank_entry
            WHERE account_code = :account AND entry_id IN (:entries)
            """).param("account", BankCsv.ACCOUNT).param("entries", byId.keySet())
            .query(StoredEntry.class).list();
        return stored.stream().anyMatch(existing -> !existing.matches(byId.get(existing.entryId())));
    }

    record StoredEntry(String entryId, String payoutReference, LocalDate bookedDate, String direction, long amountMinor) {
        boolean matches(BankCsv.Entry entry) {
            return Objects.equals(payoutReference, entry.payoutReference()) && bookedDate.equals(entry.bookedDate())
                && direction.equals(entry.direction()) && amountMinor == entry.amountMinor();
        }
    }

    private void reject(UUID id, String message) {
        sql.sql("UPDATE bank_import SET validation_error = :message WHERE id = :id")
            .param("id", id).param("message", message).update();
    }

    public View get(UUID id) {
        return sql.sql(SELECT + " WHERE b.id = :id").param("id", id).query(View.class).single();
    }

    public List<View> list(int limit, int offset) {
        return sql.sql(SELECT + " ORDER BY w.created_at DESC, b.id DESC LIMIT :limit OFFSET :offset")
            .param("limit", limit).param("offset", offset).query(View.class).list();
    }

    public record View(UUID id, LocalDate statementDate, String accountCode, String filename, String origin,
                       String status, Integer entryCount, String validationError, String error) {}
    public record Submission(View view, boolean reused) {}
}
