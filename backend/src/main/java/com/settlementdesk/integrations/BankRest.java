package com.settlementdesk.integrations;

import com.settlementdesk.banking.BankCsv;
import com.settlementdesk.banking.BankStatements;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.ObjectMapper;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;

@Service
public class BankRest {
    private final String endpoint;
    private final BankStatements statements;
    private final ObjectMapper json;
    private final RestClient client;

    public BankRest(@Value("${app.integration.bank-url:}") String endpoint, BankStatements statements,
                    ObjectMapper json, RestClient.Builder clientBuilder) {
        this.endpoint = endpoint;
        this.statements = statements;
        this.json = json;
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(2));
        factory.setReadTimeout(Duration.ofSeconds(5));
        client = clientBuilder.requestFactory(factory).baseUrl(endpoint).build();
    }

    public boolean enabled() {
        return !endpoint.isBlank();
    }

    public BankStatements.Submission pull(LocalDate date) throws IOException {
        if (!enabled()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "REST banka kaynağı etkin değil.");
        Statement statement;
        try {
            statement = client.get().uri("/api/v1/bank-statements/{account}/{date}", BankCsv.ACCOUNT, date)
                .exchange((request, response) -> {
                    if (response.getStatusCode().value() == 404) {
                        throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Bu tarihte banka ekstresi yok.");
                    }
                    if (!response.getStatusCode().is2xxSuccessful()) throw invalidResponse();
                    byte[] bytes = response.getBody().readNBytes(BankCsv.MAX_BYTES + 1);
                    if (bytes.length > BankCsv.MAX_BYTES) throw invalidResponse();
                    return json.readValue(bytes, Statement.class);
                });
            if (statement == null || !BankCsv.ACCOUNT.equals(statement.accountCode()) || !date.equals(statement.statementDate())
                    || !"TRY".equals(statement.currency()) || !statement.complete() || statement.entries() == null
                    || statement.entryCount() == null || statement.entryCount() != statement.entries().size()
                    || statement.entries().stream().anyMatch(java.util.Objects::isNull)) throw invalidResponse();
            byte[] canonical = BankCsv.encode(date, statement.entries());
            try (var reader = new BufferedReader(new StringReader(new String(canonical, StandardCharsets.UTF_8)))) {
                BankCsv.read(reader, date);
            }
        } catch (IOException | RestClientException | IllegalArgumentException | tools.jackson.core.JacksonException e) {
            throw invalidResponse();
        }
        return statements.fromRest(date, statement.entries());
    }

    private static ResponseStatusException invalidResponse() {
        return new ResponseStatusException(HttpStatus.BAD_GATEWAY, "REST banka yanıtı alınamadı veya ekstre doğrulanamadı.");
    }

    record Statement(String accountCode, LocalDate statementDate, String currency, boolean complete,
                     Integer entryCount, List<BankCsv.ExternalEntry> entries) {}
}
