package com.settlementdesk.ingestion;

import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVRecord;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.Set;
import java.util.regex.Pattern;

@Component
public class CsvContract {
    public static final int MAX_DATA_ROWS = 500_000;
    public static final String POS_HEADER =
        "schemaVersion,merchantId,branchCode,movementId,paymentReference,originalPaymentReference,type,occurredAt,amountMinor,currency";
    public static final String PROVIDER_HEADER = POS_HEADER + ",payoutId";
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z0-9_-]{1,100}");
    private static final Set<String> BRANCHES = Set.of("CANKAYA", "ERYAMAN", "KECIOREN");
    private static final Set<String> KINDS = Set.of("SALE", "REFUND", "FEE", "PAYOUT");
    private static final long ENTRY_LIMIT = 1_000_000_000_000L;

    public String header(String source) {
        return "POS".equals(source) ? POS_HEADER : PROVIDER_HEADER;
    }

    public StageRow parse(String source, int lineNumber, String text) {
        try {
            if (lineNumber > MAX_DATA_ROWS + 1) {
                return StageRow.rejected(lineNumber, "ROW_LIMIT_EXCEEDED", "CSV veri satırı sınırı aşıldı.");
            }
            if (text.length() > 16_384) {
                return StageRow.rejected(lineNumber, "ROW_TOO_LONG", "CSV satırı boyut sınırını aşıyor.");
            }
            try (var parser = CSVFormat.RFC4180.parse(new java.io.StringReader(text))) {
                var records = parser.getRecords();
                if (records.size() != 1) {
                    return StageRow.rejected(lineNumber, "INVALID_CSV", "Satır tek bir CSV kaydı içermeli.");
                }
                var record = records.getFirst();
                if (record.size() == ("PROVIDER".equals(source) ? 11 : 10)) {
                    if (!record.get(8).matches("[0-9]{1,13}") || Long.parseLong(record.get(8)) <= 0
                            || Long.parseLong(record.get(8)) > ENTRY_LIMIT) {
                        return StageRow.rejected(lineNumber, "INVALID_AMOUNT", "Tutar geçerli bir pozitif kuruş değeri olmalı.");
                    }
                    if (!"TRY".equals(record.get(9))) {
                        return StageRow.rejected(lineNumber, "UNSUPPORTED_CURRENCY", "Bu kaynakta yalnızca TRY desteklenir.");
                    }
                    if ("REFUND".equals(record.get(6)) && record.get(5).isBlank()) {
                        return StageRow.rejected(lineNumber, "MISSING_ORIGINAL_REFERENCE", "İadenin bağlı olduğu satış referansı eksik.");
                    }
                }
                return validated(source, lineNumber, record);
            }
        } catch (IOException | IllegalArgumentException e) {
            return StageRow.rejected(lineNumber, "INVALID_ROW", "CSV biçimi veya bir alanın değeri geçersiz.");
        } catch (java.time.DateTimeException e) {
            return StageRow.rejected(lineNumber, "INVALID_DATE", "İşlem zamanı RFC 3339 ve saat dilimi içermeli.");
        }
    }

    private StageRow validated(String source, int lineNumber, CSVRecord record) {
        boolean provider = "PROVIDER".equals(source);
        require(record.size() == (provider ? 11 : 10));
        String schema = record.get(0);
        String merchantId = record.get(1);
        String branch = optionalId(record.get(2));
        String externalId = id(record.get(3));
        String reference = optionalId(record.get(4));
        String original = optionalId(record.get(5));
        String kind = record.get(6);
        var occurred = OffsetDateTime.parse(record.get(7)).withOffsetSameInstant(java.time.ZoneOffset.UTC);
        require(record.get(8).matches("[0-9]{1,13}"));
        long amount = Long.parseLong(record.get(8));
        String currency = record.get(9);
        String payout = provider ? id(record.get(10)) : null;
        require(schema.equals("1") && merchantId.equals("DEMO") && KINDS.contains(kind));
        require(currency.equals("TRY") && amount > 0 && amount <= ENTRY_LIMIT);

        boolean saleOrRefund = kind.equals("SALE") || kind.equals("REFUND");
        require(provider || saleOrRefund);
        if (saleOrRefund) {
            require(branch != null && BRANCHES.contains(branch) && reference != null);
        } else {
            require(branch == null && reference == null);
        }
        if (kind.equals("REFUND")) {
            require(original != null && !original.equals(reference));
        } else {
            require(original == null);
        }
        String material = String.join("|", merchantId, empty(branch), externalId, empty(reference),
            empty(original), kind, occurred.toInstant().toString(), Long.toString(amount), currency, empty(payout));
        return new StageRow(lineNumber, merchantId, branch, externalId, reference, original, kind,
            occurred, amount, currency, payout, hash(material), "STAGED", null, null);
    }

    private static String empty(String value) {
        return value == null ? "" : value;
    }

    private static String optionalId(String value) {
        return value.isEmpty() ? null : id(value);
    }

    private static String id(String value) {
        require(IDENTIFIER.matcher(value).matches());
        return value;
    }

    private static void require(boolean valid) {
        if (!valid) {
            throw new IllegalArgumentException("Invalid settlement CSV field");
        }
    }

    public static MessageDigest digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    public static String hash(String value) {
        return HexFormat.of().formatHex(digest().digest(value.getBytes(StandardCharsets.UTF_8)));
    }

    public record StageRow(int lineNumber, String merchantId, String branch, String externalId,
                           String reference, String originalReference, String kind, OffsetDateTime occurred,
                           Long amountMinor, String currency, String payoutId, String materialHash,
                           String outcome, String errorCode, String errorMessage) {
        static StageRow rejected(int line, String code, String message) {
            return new StageRow(line, null, null, null, null, null, null, null, null, null, null, null,
                "REJECTED", code, message);
        }
    }
}
