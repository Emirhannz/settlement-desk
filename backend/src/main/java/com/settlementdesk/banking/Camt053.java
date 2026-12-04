package com.settlementdesk.banking;

import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import org.w3c.dom.Element;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;
import org.xml.sax.helpers.DefaultHandler;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.transform.stream.StreamSource;
import javax.xml.validation.Schema;
import javax.xml.validation.SchemaFactory;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Pattern;

@Component
public final class Camt053 {
    private static final String NS = "urn:iso:std:iso:20022:tech:xsd:camt.053.001.14";
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{1,100}");
    private static final long MAX_ENTRY_MINOR = 9_999_999_999_999L;
    private final Schema schema;

    public Camt053() throws IOException, SAXException {
        var factory = SchemaFactory.newDefaultInstance();
        factory.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        try (var xsd = new ClassPathResource("contracts/iso20022/camt.053.001.14.xsd").getInputStream()) {
            schema = factory.newSchema(new StreamSource(xsd));
        }
    }

    List<BankCsv.Entry> read(InputStream input, LocalDate date) throws IOException {
        Element document;
        try {
            var factory = DocumentBuilderFactory.newDefaultNSInstance();
            factory.setSchema(schema);
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            factory.setAttribute("http://www.oracle.com/xml/jaxp/properties/maxElementDepth", 96);
            factory.setXIncludeAware(false);
            var parser = factory.newDocumentBuilder();
            parser.setErrorHandler(new DefaultHandler() {
                @Override
                public void error(SAXParseException error) throws SAXException {
                    throw error;
                }
            });
            document = parser.parse(input).getDocumentElement();
        } catch (SAXParseException e) {
            throw new IllegalArgumentException("camt.053.001.14 XML doğrulaması başarısız. Satır " + e.getLineNumber() + ".");
        } catch (SAXException e) {
            throw new IllegalArgumentException("camt.053.001.14 XML doğrulaması başarısız.");
        } catch (ParserConfigurationException e) {
            throw new IllegalStateException("camt.053 parser configuration failed", e);
        }

        Element report = find(document, "BkToCstmrStmt");
        var statements = children(report, "Stmt");
        if (statements.size() != 1) throw invalid("XML dosyası bir hesap ekstresi içermeli.");
        Element statement = statements.getFirst();
        validatePage(find(report, "GrpHdr", "MsgPgntn"));
        validatePage(find(statement, "StmtPgntn"));
        if (!BankCsv.ACCOUNT.equals(value(statement, "Acct", "Id", "Othr", "Id"))
                || !"TRY".equals(value(statement, "Acct", "Ccy"))) {
            throw invalid("Ekstre hesabı DEMO-TRY-01 ve para birimi TRY olmalı.");
        }

        var period = find(statement, "FrToDt");
        if (period != null) {
            var start = LocalDateTime.parse(value(period, "FrDtTm"), DateTimeFormatter.ISO_DATE_TIME);
            var end = LocalDateTime.parse(value(period, "ToDtTm"), DateTimeFormatter.ISO_DATE_TIME);
            boolean fullDay = !end.isBefore(date.atTime(23, 59, 59)) && !end.isAfter(date.plusDays(1).atStartOfDay());
            if (!start.equals(date.atStartOfDay()) || !fullDay) {
                throw invalid("Ekstre dönemi seçilen tek güne karşılık gelmeli.");
            }
        }

        var lines = children(statement, "Ntry");
        if (lines.size() > BankCsv.MAX_ENTRIES) throw invalid("XML ekstresi hareket sınırını aşıyor.");
        var count = value(statement, "TxsSummry", "TtlNtries", "NbOfNtries");
        if (!count.isEmpty() && Integer.parseInt(count) != lines.size()) {
            throw invalid("XML özetindeki hareket sayısı dosyayla uyuşmuyor.");
        }

        var entries = new ArrayList<BankCsv.Entry>(lines.size());
        var ids = new HashSet<String>();
        long delta = 0;
        for (Element line : lines) {
            int position = entries.size() + 1;
            try {
                var entry = entry(line, position, date);
                if (!ids.add(entry.entryId())) throw invalid("Hareket kimliği tekrarlanıyor.");
                delta = Math.addExact(delta, "CREDIT".equals(entry.direction()) ? entry.amountMinor() : -entry.amountMinor());
                entries.add(entry);
            } catch (IllegalArgumentException | ArithmeticException | java.time.DateTimeException e) {
                throw invalid("XML hareketi " + position + ". " + e.getMessage());
            }
        }
        long opening = balance(statement, "OPBD", date);
        long closing = balance(statement, "CLBD", date);
        if (Math.addExact(opening, delta) != closing) throw invalid("Açılış bakiyesi ve hareketler kapanış bakiyesini tutturmuyor.");
        return entries;
    }

    private static BankCsv.Entry entry(Element line, int position, LocalDate date) {
        String id = value(line, "AcctSvcrRef");
        if (id.isEmpty()) id = value(line, "NtryRef");
        if (!ID.matcher(id).matches()) throw invalid("Geçerli banka hareket kimliği gerekli.");
        if (!"BOOK".equals(value(line, "Sts", "Cd"))) throw invalid("Hareket muhasebeleşmiş (BOOK) olmalı.");
        if (!date.equals(readDate(find(line, "BookgDt")))) throw invalid("Hareket tarihi ekstre günüyle uyuşmuyor.");
        String direction = direction(value(line, "CdtDbtInd"));
        long minor = amount(find(line, "Amt"));
        if (minor <= 0 || minor > MAX_ENTRY_MINOR) throw invalid("Hareket tutarı desteklenen sınırlar dışında.");

        var transactions = children(line, "NtryDtls").stream()
            .flatMap(details -> children(details, "TxDtls").stream()).toList();
        String reference = null;
        String reversal = value(line, "RvslInd");
        if (transactions.size() == 1 && !isTrue(reversal)) {
            String candidate = value(transactions.getFirst(), "Refs", "EndToEndId");
            if (ID.matcher(candidate).matches() && !"NOTPROVIDED".equalsIgnoreCase(candidate)) reference = candidate;
        }
        return new BankCsv.Entry(position, id, reference, date, direction, minor);
    }

    private static long balance(Element statement, String code, LocalDate date) {
        var balances = children(statement, "Bal").stream()
            .filter(balance -> code.equals(value(balance, "Tp", "CdOrPrtry", "Cd"))).toList();
        if (balances.size() != 1) throw invalid("Bir açılış (OPBD) ve bir kapanış (CLBD) bakiyesi gerekli.");
        var balance = balances.getFirst();
        LocalDate booked = readDate(find(balance, "Dt"));
        if (!date.equals(booked) && !("OPBD".equals(code) && date.minusDays(1).equals(booked))) {
            throw invalid("Bakiye tarihi ekstre günüyle uyuşmuyor.");
        }
        long value = amount(find(balance, "Amt"));
        return "CREDIT".equals(direction(value(balance, "CdtDbtInd"))) ? value : -value;
    }

    private static long amount(Element amount) {
        if (amount == null || !"TRY".equals(amount.getAttribute("Ccy"))) throw invalid("Tutar para birimi TRY olmalı.");
        try {
            return new BigDecimal(amount.getTextContent().strip()).movePointRight(2).longValueExact();
        } catch (ArithmeticException e) {
            throw invalid("TRY tutarı kuruşa tam olarak çevrilemiyor.");
        }
    }

    private static String direction(String direction) {
        return switch (direction) {
            case "CRDT" -> "CREDIT";
            case "DBIT" -> "DEBIT";
            default -> throw invalid("Hareket yönü geçersiz.");
        };
    }

    private static LocalDate readDate(Element choice) {
        var date = value(choice, "Dt");
        if (!date.isEmpty()) return LocalDate.parse(date, DateTimeFormatter.ISO_DATE);
        var dateTime = value(choice, "DtTm");
        if (dateTime.isEmpty()) throw invalid("Muhasebe tarihi gerekli.");
        return LocalDate.parse(dateTime, DateTimeFormatter.ISO_DATE_TIME);
    }

    private static void validatePage(Element page) {
        if (page != null && (Integer.parseInt(value(page, "PgNb")) != 1 || !isTrue(value(page, "LastPgInd")))) {
            throw invalid("İlk ve son sayfanın aynı dosyada olduğu eksiksiz bir ekstre gerekli.");
        }
    }

    private static boolean isTrue(String value) {
        return "true".equals(value) || "1".equals(value);
    }

    private static String value(Element root, String... path) {
        var item = find(root, path);
        return item == null ? "" : item.getTextContent().strip();
    }

    private static Element find(Element root, String... path) {
        for (String name : path) {
            Element match = null;
            for (var node = root == null ? null : root.getFirstChild(); node != null; node = node.getNextSibling()) {
                if (node instanceof Element child && NS.equals(child.getNamespaceURI()) && name.equals(child.getLocalName())) {
                    match = child;
                    break;
                }
            }
            root = match;
        }
        return root;
    }

    private static List<Element> children(Element parent, String name) {
        var result = new ArrayList<Element>();
        for (var node = parent == null ? null : parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element child && NS.equals(child.getNamespaceURI()) && name.equals(child.getLocalName())) {
                result.add(child);
            }
        }
        return result;
    }

    private static IllegalArgumentException invalid(String message) {
        return new IllegalArgumentException(message);
    }
}
