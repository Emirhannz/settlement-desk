package com.settlementdesk.legacy;

import org.apache.commons.csv.CSVFormat;
import org.springframework.core.io.ClassPathResource;
import org.springframework.ws.server.endpoint.annotation.Endpoint;
import org.springframework.ws.server.endpoint.annotation.PayloadRoot;
import org.springframework.ws.server.endpoint.annotation.RequestPayload;
import org.springframework.ws.server.endpoint.annotation.ResponsePayload;
import org.springframework.ws.soap.server.endpoint.annotation.FaultCode;
import org.springframework.ws.soap.server.endpoint.annotation.SoapFault;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;

@Endpoint
public class ReportEndpoint {
    static final String NS = "urn:settlement-desk:provider:v1";
    private static final String[] FIELDS = {
        "merchantId", "branchCode", "movementId", "paymentReference", "originalPaymentReference",
        "type", "occurredAt", "amountMinor", "currency", "payoutId"
    };

    @PayloadRoot(namespace = NS, localPart = "GetSettlementReportRequest")
    @ResponsePayload
    public Element report(@RequestPayload Element request) throws IOException, ParserConfigurationException {
        LocalDate date;
        try {
            date = LocalDate.parse(value(request, "reportDate"));
        } catch (DateTimeParseException e) {
            throw new InvalidRequest();
        }
        if (!"DEMO".equals(value(request, "accountCode"))) throw new ReportNotFound();
        var file = new ClassPathResource("reports/provider-" + date + ".csv");
        if (!file.exists()) throw new ReportNotFound();

        Document response = DocumentBuilderFactory.newDefaultNSInstance().newDocumentBuilder().newDocument();
        Element body = child(response, "GetSettlementReportResponse", null);
        response.appendChild(body);
        child(response, body, "accountCode", "DEMO");
        child(response, body, "reportDate", date.toString());
        try (var reader = new InputStreamReader(file.getInputStream(), StandardCharsets.UTF_8);
             var parser = CSVFormat.RFC4180.builder().setHeader().setSkipHeaderRecord(true).get().parse(reader)) {
            var rows = parser.getRecords();
            var payout = rows.getLast();
            child(response, body, "reportId", payout.get("payoutId"));
            child(response, body, "detailCount", Integer.toString(rows.size() - 1));
            for (var record : rows) {
                var row = child(response, body, "row", null);
                for (String field : FIELDS) child(response, row, field, record.get(field));
            }
        }
        return body;
    }

    private static String value(Element request, String field) {
        var matches = request.getElementsByTagNameNS(NS, field);
        if (matches.getLength() != 1) throw new InvalidRequest();
        return matches.item(0).getTextContent();
    }

    private static Element child(Document document, Element parent, String name, String text) {
        var node = child(document, name, text);
        parent.appendChild(node);
        return node;
    }

    private static Element child(Document document, String name, String text) {
        var element = document.createElementNS(NS, name);
        if (text != null) element.setTextContent(text);
        return element;
    }

    @SoapFault(faultCode = FaultCode.CLIENT, faultStringOrReason = "REPORT_NOT_FOUND")
    public static class ReportNotFound extends RuntimeException {}

    @SoapFault(faultCode = FaultCode.CLIENT, faultStringOrReason = "INVALID_REQUEST")
    public static class InvalidRequest extends RuntimeException {}
}
