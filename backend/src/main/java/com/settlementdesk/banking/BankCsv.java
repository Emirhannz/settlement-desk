package com.settlementdesk.banking;

import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVPrinter;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Pattern;

public final class BankCsv {
    public static final String ACCOUNT = "DEMO-TRY-01";
    public static final int MAX_BYTES = 2 * 1024 * 1024;
    public static final int MAX_ENTRIES = 10000;
    public static final String HEADER = "recordType,accountCode,statementDate,entryId,payoutReference,bookedDate,direction,amountMinor,currency,detailCount";
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{1,100}");

    private BankCsv() {}

    public static List<Entry> read(BufferedReader input, LocalDate statementDate) throws IOException {
        String header = input.readLine();
        if (header == null || !HEADER.equals(header.replaceFirst("^\uFEFF", ""))) {
            throw new IllegalArgumentException("Banka ekstresi başlığı geçersiz.");
        }
        var entries = new ArrayList<Entry>();
        var ids = new HashSet<String>();
        String line;
        int lineNumber = 1;
        boolean complete = false;
        while ((line = input.readLine()) != null) {
            lineNumber++;
            if (complete || line.length() > 16384) {
                throw new IllegalArgumentException("Ekstre kapanışından sonra satır var veya satır çok uzun: " + lineNumber);
            }
            try (var csv = CSVFormat.RFC4180.parse(new java.io.StringReader(line))) {
                var records = csv.getRecords();
                if (records.size() != 1) throw new IllegalArgumentException();
                var row = records.getFirst();
                if (row.size() != 10 || !ACCOUNT.equals(row.get(1)) || !statementDate.toString().equals(row.get(2))
                        || !"TRY".equals(row.get(8))) throw new IllegalArgumentException();
                if ("STATEMENT".equals(row.get(0))) {
                    if (!Integer.toString(entries.size()).equals(row.get(9))) throw new IllegalArgumentException();
                    for (int i = 3; i <= 7; i++) if (!row.get(i).isEmpty()) throw new IllegalArgumentException();
                    complete = true;
                } else {
                    if (!"ENTRY".equals(row.get(0)) || entries.size() >= MAX_ENTRIES || !row.get(9).isEmpty()) {
                        throw new IllegalArgumentException();
                    }
                    String id = row.get(3);
                    String ref = row.get(4);
                    String direction = row.get(6);
                    String amount = row.get(7);
                    if (!ID.matcher(id).matches() || !ids.add(id)
                            || (!ref.isEmpty() && !ID.matcher(ref).matches())
                            || !statementDate.toString().equals(row.get(5))
                            || !("CREDIT".equals(direction) || "DEBIT".equals(direction))
                            || !amount.matches("[1-9][0-9]{0,12}")) throw new IllegalArgumentException();
                    entries.add(new Entry(lineNumber, id, ref.isEmpty() ? null : ref, statementDate,
                        direction, Long.parseLong(amount)));
                }
            } catch (RuntimeException | IOException e) {
                throw new IllegalArgumentException("Banka ekstresinde geçersiz veri: satır " + lineNumber);
            }
        }
        if (!complete) throw new IllegalArgumentException("Ekstre kapanış kaydı eksik.");
        return entries;
    }

    public static byte[] encode(LocalDate date, List<ExternalEntry> entries) throws IOException {
        if (entries.size() > MAX_ENTRIES) throw new IllegalArgumentException("Ekstre satır sınırını aşıyor.");
        var output = new StringWriter();
        try (var writer = new CSVPrinter(output, CSVFormat.RFC4180.withRecordSeparator("\n"))) {
            writer.printRecord((Object[]) HEADER.split(","));
            for (var entry : entries) {
                writer.printRecord("ENTRY", ACCOUNT, date, entry.entryId(), entry.payoutReference(),
                    entry.bookedDate(), entry.direction(), entry.amountMinor(), entry.currency(), "");
            }
            writer.printRecord("STATEMENT", ACCOUNT, date, "", "", "", "", "", "TRY", entries.size());
        }
        var bytes = output.toString().getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_BYTES) throw new IllegalArgumentException("Ekstre boyut sınırını aşıyor.");
        return bytes;
    }

    record Entry(int lineNumber, String entryId, String payoutReference, LocalDate bookedDate, String direction,
                 long amountMinor) {}

    public record ExternalEntry(String entryId, String payoutReference, LocalDate bookedDate, String direction,
                                String amountMinor, String currency) {}
}
