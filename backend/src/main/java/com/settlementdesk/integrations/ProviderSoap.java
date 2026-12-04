package com.settlementdesk.integrations;

import com.settlementdesk.ingestion.CsvContract;
import com.settlementdesk.ingestion.ImportService;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVPrinter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.unit.DataSize;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.ws.client.WebServiceClientException;
import org.springframework.ws.client.core.WebServiceTemplate;
import org.springframework.ws.soap.client.SoapFaultClientException;
import org.springframework.ws.soap.client.core.SoapActionCallback;
import org.springframework.ws.soap.saaj.SaajSoapMessageFactory;
import org.springframework.ws.transport.http.HttpUrlConnectionMessageSender;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.xml.sax.SAXException;

import javax.xml.XMLConstants;
import javax.xml.transform.dom.DOMResult;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamSource;
import javax.xml.validation.Schema;
import javax.xml.validation.SchemaFactory;
import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

@Service
public class ProviderSoap {
    private static final String NS = "urn:settlement-desk:provider:v1";
    private static final String ACCOUNT = "DEMO";
    private static final String[] FIELDS = {
        "merchantId", "branchCode", "movementId", "paymentReference", "originalPaymentReference",
        "type", "occurredAt", "amountMinor", "currency", "payoutId"
    };
    private final String endpoint;
    private final ImportService imports;
    private final CsvContract csv;
    private final Schema schema;
    private final WebServiceTemplate template;

    public ProviderSoap(@Value("${app.integration.soap-url:}") String endpoint, ImportService imports, CsvContract csv)
            throws IOException, SAXException {
        this.endpoint = endpoint;
        this.imports = imports;
        this.csv = csv;
        var factory = SchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI);
        factory.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        try (var xsd = new ClassPathResource("contracts/settlement.xsd").getInputStream()) {
            schema = factory.newSchema(new StreamSource(xsd));
        }
        var messages = new SaajSoapMessageFactory();
        messages.setMaxMessageSize(DataSize.ofMegabytes(2));
        messages.afterPropertiesSet();
        var sender = new HttpUrlConnectionMessageSender();
        sender.setConnectionTimeout(Duration.ofSeconds(2));
        sender.setReadTimeout(Duration.ofSeconds(5));
        template = new WebServiceTemplate(messages);
        template.setMessageSender(sender);
    }

    public boolean enabled() {
        return !endpoint.isBlank();
    }

    public ImportService.Submission pull(LocalDate date) throws IOException {
        if (!enabled()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "SOAP kaynağı etkin değil.");
        var request = """
            <GetSettlementReportRequest xmlns="%s">
              <accountCode>%s</accountCode><reportDate>%s</reportDate>
            </GetSettlementReportRequest>
            """.formatted(NS, ACCOUNT, date);
        byte[] normalized;
        try {
            var response = new DOMResult();
            if (!template.sendSourceAndReceiveToResult(endpoint, new StreamSource(new StringReader(request)),
                new SoapActionCallback(NS + ":GetSettlementReport"), response)) throw invalidResponse();
            var root = ((Document) response.getNode()).getDocumentElement();
            schema.newValidator().validate(new DOMSource(root));
            normalized = normalize(root, date);
        } catch (SoapFaultClientException e) {
            if ("REPORT_NOT_FOUND".equals(e.getFaultStringOrReason())) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Bu tarihte SOAP sağlayıcı raporu yok.");
            }
            throw invalidResponse();
        } catch (IOException | SAXException | WebServiceClientException | IllegalArgumentException e) {
            throw invalidResponse();
        }
        return imports.fromSoap(date, "provider-soap-" + date + ".csv", normalized);
    }

    private byte[] normalize(Element root, LocalDate date) throws IOException {
        if (!"GetSettlementReportResponse".equals(root.getLocalName()) || !ACCOUNT.equals(value(root, "accountCode"))
                || !date.toString().equals(value(root, "reportDate"))) throw invalidResponse();
        var items = root.getElementsByTagNameNS(NS, "row");
        if (items.getLength() > 10001 || Integer.parseInt(value(root, "detailCount")) != items.getLength() - 1) throw invalidResponse();
        String payout = value(root, "reportId");
        var output = new StringWriter();
        output.append(CsvContract.PROVIDER_HEADER).append('\n');
        for (int i = 0; i < items.getLength(); i++) {
            Element item = (Element) items.item(i);
            List<String> fields = new ArrayList<>();
            fields.add("1");
            for (String field : FIELDS) fields.add(value(item, field));
            if (!ACCOUNT.equals(fields.get(1)) || !payout.equals(fields.getLast())
                || (i == items.getLength() - 1) != "PAYOUT".equals(fields.get(6))) throw invalidResponse();
            var line = new StringWriter();
            try (var printer = new CSVPrinter(line, CSVFormat.RFC4180.builder().setRecordSeparator("\n").get())) {
                printer.printRecord(fields);
            }
            String record = line.toString().stripTrailing();
            if (record.contains("\n") || record.contains("\r") || !"STAGED".equals(csv.parse("PROVIDER", i + 2, record).outcome())) {
                throw invalidResponse();
            }
            output.append(line.toString());
        }
        return output.toString().getBytes(StandardCharsets.UTF_8);
    }

    private static String value(Element node, String field) {
        return node.getElementsByTagNameNS(NS, field).item(0).getTextContent();
    }

    private static ResponseStatusException invalidResponse() {
        return new ResponseStatusException(HttpStatus.BAD_GATEWAY, "SOAP sağlayıcı yanıtı alınamadı veya rapor doğrulanamadı.");
    }
}
