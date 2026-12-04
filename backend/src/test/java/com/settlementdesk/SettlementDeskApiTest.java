package com.settlementdesk;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.StreamSupport;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@EnabledIfEnvironmentVariable(named = "SETTLEMENT_TEST_JDBC_URL", matches = "jdbc:postgresql:.+")
class SettlementDeskApiTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Path SAMPLES = Files.isDirectory(Path.of("samples"))
        ? Path.of("samples") : Path.of("..", "samples");
    private static final String OPERATOR_PASSWORD = "integration-operator";
    private static final String REVIEWER_PASSWORD = "integration-reviewer";
    private static final String POS_DATE = "2026-12-01";
    private static final String FIRST_REPORT = "2026-12-02";
    private static final String LATER_REPORT = "2026-12-03";
    private static final String POS_FIXTURE = "golden/pos-2026-12-01.csv";
    private static final String FIRST_FIXTURE = "golden/provider-2026-12-02.csv";
    private static final String LATER_FIXTURE = "golden/provider-2026-12-03.csv";
    private static final String MISSING_REFERENCE = "ODEME-4821";
    private static final Duration JOB_TIMEOUT = Duration.ofSeconds(25);

    @LocalServerPort
    int port;

    @DynamicPropertySource
    static void integrationProperties(DynamicPropertyRegistry registry) {
        String url = System.getenv("SETTLEMENT_TEST_JDBC_URL");
        String schema = "test_" + UUID.randomUUID().toString().replace("-", "");
        String queryStart = url.contains("?") ? "&" : "?";
        Path rawDirectory;
        try {
            rawDirectory = Files.createTempDirectory("settlement-desk-api-test-");
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
        registry.add("spring.datasource.url", () -> url + queryStart + "currentSchema=" + schema);
        registry.add("spring.datasource.username",
            () -> System.getenv().getOrDefault("SETTLEMENT_TEST_DB_USERNAME", "settlement"));
        registry.add("spring.datasource.password",
            () -> System.getenv().getOrDefault("SETTLEMENT_TEST_DB_PASSWORD", "settlement"));
        registry.add("spring.flyway.default-schema", () -> schema);
        registry.add("app.raw-dir", rawDirectory::toString);
        registry.add("app.operator-password", () -> OPERATOR_PASSWORD);
        registry.add("app.reviewer-password", () -> REVIEWER_PASSWORD);
        registry.add("app.worker-delay", () -> "25");
        registry.add("app.chunk-size", () -> "2");
    }

    @Test
    void tracesALatePayoutAndAcceptsOnlyOneConcurrentDecision() throws Exception {
        JsonNode golden = JSON.readTree(Files.readString(SAMPLES.resolve("golden/expected.json")));
        JsonNode firstPayout = golden.path("firstPayout");
        JsonNode laterPayout = golden.path("nextPayout");

        var operator = login("operator", OPERATOR_PASSWORD);
        JsonNode pos = operator.upload("POS", POS_DATE, POS_FIXTURE);
        JsonNode firstReport = operator.upload("PROVIDER", FIRST_REPORT, FIRST_FIXTURE);
        String posId = pos.path("id").asText();
        String providerId = firstReport.path("id").asText();

        JsonNode replayedPos = operator.upload("POS", POS_DATE, POS_FIXTURE);
        assertThat(replayedPos.path("id").asText()).isEqualTo(posId);
        assertThat(replayedPos.path("acceptedRows").asInt()).isEqualTo(5);

        JsonNode firstRun = operator.reconcile(posId, List.of(providerId));
        String firstRunId = firstRun.path("id").asText();
        assertMoney(firstRun, "expectedMinor", firstPayout.path("expectedNetMinor").asLong());
        assertMoney(firstRun, "reportedMinor", firstPayout.path("reportedNetMinor").asLong());
        assertMoney(firstRun, "differenceMinor", firstPayout.path("expectedMinusReportedMinor").asLong());
        assertThat(firstRun.path("matchedCount").asInt()).isEqualTo(firstPayout.path("matchedMovements").asInt());
        assertThat(firstRun.path("caseCount").asInt()).isEqualTo(firstPayout.path("openMovements").asInt());
        assertThat(operator.reconcile(posId, List.of(providerId)).path("id").asText()).isEqualTo(firstRunId);

        JsonNode open = operator.json(operator.get("/cases?runId=" + firstRunId), 200).get(0);
        String caseId = open.path("id").asText();
        assertThat(open.path("reference").asText()).isEqualTo(MISSING_REFERENCE);
        assertThat(open.path("branch").asText()).isEqualTo("CANKAYA");
        assertThat(open.path("status").asText()).isEqualTo("OPEN");
        assertThat(open.path("reason").asText()).isEqualTo("MISSING_FROM_PAYOUT");

        JsonNode laterReport = operator.upload("PROVIDER", LATER_REPORT, LATER_FIXTURE);
        JsonNode evidenceRun = operator.reconcile(posId, List.of(providerId, laterReport.path("id").asText()));
        assertThat(evidenceRun.path("id").asText()).isNotEqualTo(firstRunId);
        assertMoney(evidenceRun, "differenceMinor", laterPayout.path("historicalVarianceMinor").asLong());
        JsonNode originalRun = operator.json(operator.get("/runs/" + firstRunId), 200);
        assertMoney(originalRun, "differenceMinor", firstPayout.path("expectedMinusReportedMinor").asLong());

        var evidenceResponse = operator.get("/cases/" + caseId);
        JsonNode evidence = operator.json(evidenceResponse, 200);
        assertThat(evidence.path("status").asText()).isEqualTo("EVIDENCE_FOUND");
        assertThat(evidence.path("reason").asText()).isEqualTo("LATE_PAYOUT");
        assertThat(evidenceValues(evidence, "payoutId"))
            .contains(laterPayout.path("id").asText());
        assertThat(evidenceValues(evidence, "reference"))
            .containsOnly(laterPayout.path("newEvidenceReference").asText());
        String version = evidenceResponse.headers().firstValue("ETag").orElseThrow();
        assertThat(operator.decide(caseId, version, "Operatör kapatmaya çalışıyor.").statusCode())
            .isEqualTo(403);

        var reviewerA = login("reviewer", REVIEWER_PASSWORD);
        var reviewerB = login("reviewer", REVIEWER_PASSWORD);
        String firstReason = "İlk incelemeci, sonraki hakedişle doğruladı.";
        String secondReason = "İkinci incelemeci, aynı kanıtı değerlendirdi.";
        var ready = new CountDownLatch(2);
        var release = new CountDownLatch(1);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = pool.submit(() -> reviewerA.decideTogether(caseId, version, firstReason, ready, release));
            var second = pool.submit(() -> reviewerB.decideTogether(caseId, version, secondReason, ready, release));
            boolean bothReady = ready.await(10, TimeUnit.SECONDS);
            release.countDown();
            assertThat(bothReady).isTrue();
            assertThat(List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)))
                .containsExactlyInAnyOrder(200, 412);
        }

        JsonNode closed = operator.json(operator.get("/cases/" + caseId), 200);
        assertThat(closed.path("status").asText()).isEqualTo("CLOSED");
        var closingEvents = StreamSupport.stream(closed.path("history").spliterator(), false)
            .filter(event -> event.path("status").asText().equals("CLOSED")).toList();
        assertThat(closingEvents).hasSize(1);
        assertThat(closingEvents.getFirst().path("actor").asText()).isEqualTo("reviewer");
        assertThat(closingEvents.getFirst().path("reason").asText()).isIn(firstReason, secondReason);
    }

    @Test
    void distinguishesIdenticalMovementsFromConflictsAndInvalidRows() throws Exception {
        var operator = login("operator", OPERATOR_PASSWORD);

        JsonNode first = operator.upload("POS", POS_DATE, POS_FIXTURE);
        JsonNode duplicate = operator.upload("POS", POS_DATE, "edge/repeated-pos.csv");
        assertThat(duplicate.path("id").asText()).isNotEqualTo(first.path("id").asText());
        assertThat(duplicate.path("totalRows").asInt()).isEqualTo(1);
        assertThat(duplicate.path("acceptedRows").asInt()).isZero();
        assertThat(duplicate.path("duplicateRows").asInt()).isEqualTo(1);

        JsonNode conflict = operator.upload("POS", POS_DATE, "edge/conflicting-pos.csv");
        assertThat(conflict.path("rejectedRows").asInt()).isEqualTo(1);
        JsonNode conflictErrors = operator.json(operator.get("/imports/" + conflict.path("id").asText() + "/errors"), 200);
        assertThat(conflictErrors.get(0).path("code").asText()).isEqualTo("MOVEMENT_CONFLICT");

        JsonNode invalid = operator.upload("POS", "2026-12-05", "edge/invalid-pos.csv");
        assertThat(invalid.path("totalRows").asInt()).isEqualTo(3);
        assertThat(invalid.path("rejectedRows").asInt()).isEqualTo(2);
        JsonNode errors = operator.json(operator.get("/imports/" + invalid.path("id").asText() + "/errors"), 200);
        var errorLines = StreamSupport.stream(errors.spliterator(), false)
            .map(error -> error.path("lineNumber").asInt()).toList();
        assertThat(errorLines).containsExactlyInAnyOrder(3, 4);
        var codes = StreamSupport.stream(errors.spliterator(), false).map(error -> error.path("code").asText()).toList();
        assertThat(codes).containsExactlyInAnyOrder("INVALID_AMOUNT", "MISSING_ORIGINAL_REFERENCE");
    }

    @Test
    void includesOnlyDueMovementsAndRequiresTheSamePaymentReference() throws Exception {
        var operator = login("operator", OPERATOR_PASSWORD);
        JsonNode pos = operator.upload("POS", "2026-12-05", "edge/cutoff-pos.csv");
        JsonNode provider = operator.upload("PROVIDER", "2026-12-06", "edge/same-amount-provider.csv");
        JsonNode run = operator.reconcile("2026-12-05", pos.path("id").asText(),
            List.of(provider.path("id").asText()));
        assertMoney(run, "expectedMinor", 50_000);
        assertThat(run.path("matchedCount").asInt()).isZero();
        JsonNode cases = operator.json(operator.get("/cases?runId=" + run.path("id").asText()), 200);
        var references = StreamSupport.stream(cases.spliterator(), false)
            .map(item -> item.path("reference").asText()).toList();
        assertThat(references).containsExactlyInAnyOrder("EDGE-BEFORE-CUTOFF", "EDGE-OTHER-750");

        JsonNode sameAmount = operator.upload("POS", "2026-12-05", "edge/same-amount-pos.csv");
        JsonNode equalTotals = operator.reconcile("2026-12-05", sameAmount.path("id").asText(),
            List.of(provider.path("id").asText()));
        assertMoney(equalTotals, "differenceMinor", 0);
        assertThat(equalTotals.path("matchedCount").asInt()).isZero();
        assertThat(equalTotals.path("caseCount").asInt()).isEqualTo(2);
    }

    @Test
    void verifiesBankCoverageAndKeepsSeparateVersionedEvidence() throws Exception {
        var operator = login("operator", OPERATOR_PASSWORD);
        var reviewer = login("reviewer", REVIEWER_PASSWORD);
        String provider = operator.upload("PROVIDER", FIRST_REPORT, FIRST_FIXTURE).path("id").asText();

        String dayOne = operator.bankStatement(FIRST_REPORT, "bank-2026-12-02.csv");
        String empty = operator.bankStatement(LATER_REPORT, "bank-2026-12-03-empty.csv");
        String mismatch = operator.bankStatement(LATER_REPORT, "bank-2026-12-03-mismatch.csv");
        String ambiguous = operator.bankStatement(LATER_REPORT, "bank-2026-12-03-ambiguous.csv");
        String correct = operator.bankStatement(LATER_REPORT, "bank-2026-12-03.csv");
        String late = operator.bankStatement("2026-12-04", "bank-2026-12-04-late.csv");

        assertThat(operator.bankCheck(provider, dayOne).path("run").path("outcome").asText()).isEqualTo("WAITING");
        assertThat(operator.json(operator.get("/bank-cases"), 200).size()).isZero();
        assertThat(operator.bankCheck(provider, dayOne, empty).path("run").path("outcome").asText()).isEqualTo("MISSING");
        var initial = operator.json(operator.get("/bank-cases"), 200);
        assertThat(initial.size()).isEqualTo(1);
        String path = "/bank-cases/" + initial.get(0).path("id").asText();

        var discrepancy = operator.bankCheck(provider, dayOne, mismatch).path("run");
        assertThat(discrepancy.path("outcome").asText()).isEqualTo("MISMATCH");
        assertMoney(discrepancy, "differenceMinor", 25_000L);
        var uncertain = operator.bankCheck(provider, dayOne, ambiguous);
        assertThat(uncertain.path("run").path("outcome").asText()).isEqualTo("AMBIGUOUS");
        assertThat(uncertain.path("evidence").size()).isEqualTo(2);
        assertThat(operator.bankCheck(provider, dayOne, empty, late).path("run").path("outcome").asText())
            .isEqualTo("VERIFIED_LATE");

        var verified = operator.bankCheck(provider, dayOne, correct);
        assertThat(verified.path("run").path("outcome").asText()).isEqualTo("VERIFIED");
        assertThat(verified.path("evidence").get(0).path("entryId").asText()).isEqualTo("BANK-1203-01");
        assertThat(verified.path("statements").size()).isEqualTo(2);
        assertThat(operator.bankCheck(provider, correct, dayOne).path("run").path("id").asText())
            .isEqualTo(verified.path("run").path("id").asText());

        var view = operator.get(path);
        String version = view.headers().firstValue("ETag").orElseThrow();
        assertThat(operator.json(view, 200).path("item").path("status").asText()).isEqualTo("EVIDENCE_FOUND");
        var headers = Map.of("If-Match", version);
        var reason = Map.of("reason", "Banka kapanış belgesi doğrulandı.");
        operator.post(path + "/decisions", reason, headers, 403);
        var closed = reviewer.post(path + "/decisions", reason, headers, 200);
        assertThat(closed.path("item").path("status").asText()).isEqualTo("CLOSED");
        assertThat(closed.path("history").size()).isEqualTo(6);
        reviewer.post(path + "/decisions", reason, headers, 412);
    }

    @Test
    void validatesCamtXmlAndReusesTheSameOriginalFile() throws Exception {
        var operator = login("operator", OPERATOR_PASSWORD);
        String fixture = "camt053/bank-2026-12-03.xml";
        var response = operator.uploadFile("/bank-imports", fixture, "statementDate", LATER_REPORT, "format", "CAMT053");
        var accepted = operator.json(response, 202);
        assertThat(response.headers().firstValue("X-Import-Reused")).contains("false");
        var imported = operator.await("/bank-imports", accepted);
        assertThat(imported.path("origin").asText()).isEqualTo("CAMT053");
        assertThat(imported.path("entryCount").asInt()).isEqualTo(1);

        var replay = operator.uploadFile("/bank-imports", fixture, "statementDate", LATER_REPORT, "format", "CAMT053");
        assertThat(replay.headers().firstValue("X-Import-Reused")).contains("true");
        assertThat(operator.json(replay, 202).path("id").asText()).isEqualTo(accepted.path("id").asText());

        var balance = operator.uploadFile("/bank-imports", "camt053/bank-2026-12-03-invalid-balance.xml",
            "statementDate", LATER_REPORT, "format", "CAMT053");
        var rejected = operator.await("/bank-imports", operator.json(balance, 202));
        assertThat(rejected.path("entryCount").isNull()).isTrue();
        assertThat(rejected.path("validationError").asText()).contains("kapanış bakiyesini");

        var schema = operator.uploadFile("/bank-imports", FIRST_FIXTURE, "statementDate", FIRST_REPORT, "format", "CAMT053");
        var malformed = operator.await("/bank-imports", operator.json(schema, 202));
        assertThat(malformed.path("entryCount").isNull()).isTrue();
        assertThat(malformed.path("validationError").asText()).contains("camt.053.001.14 XML doğrulaması");
    }

    private ApiSession login(String user, String password) throws Exception {
        var session = new ApiSession("http://127.0.0.1:" + port + "/api/v1");
        var request = session.withCsrf("/auth/login")
            .header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString("username=" + user + "&password=" + password));
        session.json(session.send(request), 204);
        return session;
    }

    private static List<String> evidenceValues(JsonNode reviewCase, String field) {
        return StreamSupport.stream(reviewCase.path("sourceEvidence").spliterator(), false)
            .map(item -> item.path(field).asText("")).filter(value -> !value.isBlank()).toList();
    }

    private static void assertMoney(JsonNode response, String field, long expected) {
        assertThat(response.path(field).asText()).as(field).isEqualTo(Long.toString(expected));
    }

    private static final class ApiSession {
        private final String base;
        private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
            .build();

        private ApiSession(String base) {
            this.base = base;
        }

        private HttpRequest.Builder request(String path) {
            return HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(10));
        }

        private HttpRequest.Builder withCsrf(String path) throws Exception {
            JsonNode csrf = json(get("/auth/csrf"), 200);
            return request(path).header(csrf.path("headerName").asText(), csrf.path("token").asText());
        }

        private HttpResponse<String> send(HttpRequest.Builder builder) throws IOException, InterruptedException {
            return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
        }

        private HttpResponse<String> get(String path) throws IOException, InterruptedException {
            return send(request(path).GET());
        }

        private JsonNode json(HttpResponse<String> response, int status) {
            assertThat(response.statusCode()).as("%s %s: %s",
                response.request().method(), response.uri(), response.body()).isEqualTo(status);
            return response.body().isBlank() ? JSON.createObjectNode() : JSON.readTree(response.body());
        }

        private JsonNode upload(String source, String date, String fixture) throws Exception {
            return await("/imports", json(uploadFile("/imports", fixture, "source", source, "reportDate", date), 202));
        }

        private String bankStatement(String date, String fixture) throws Exception {
            var received = json(uploadFile("/bank-imports", "bank/" + fixture, "statementDate", date), 202);
            var imported = await("/bank-imports", received);
            assertThat(imported.path("entryCount").isInt()).as("%s", imported).isTrue();
            return imported.path("id").asText();
        }

        private HttpResponse<String> uploadFile(String endpoint, String fixture, String... fields) throws Exception {
            Path path = SAMPLES.resolve(fixture);
            String boundary = "fixture-" + UUID.randomUUID();
            var body = new StringBuilder();
            for (int i = 0; i < fields.length; i += 2) {
                body.append(formValue(boundary, fields[i], fields[i + 1]));
            }
            body.append("--").append(boundary).append("\r\n")
                .append("Content-Disposition: form-data; name=\"file\"; filename=\"")
                .append(path.getFileName()).append("\"\r\n")
                .append("Content-Type: ").append(fixture.endsWith(".xml") ? "application/xml" : "text/csv")
                .append("\r\n\r\n").append(Files.readString(path))
                .append("\r\n--").append(boundary).append("--\r\n");
            var request = withCsrf(endpoint).header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()));
            return send(request);
        }

        private JsonNode post(String endpoint, Map<String, ?> body, Map<String, String> headers, int status) throws Exception {
            var request = withCsrf(endpoint).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)));
            headers.forEach(request::header);
            return json(send(request), status);
        }

        private JsonNode bankCheck(String provider, String... statements) throws Exception {
            var received = post("/bank-runs", Map.of("providerImportId", provider, "statementIds", List.of(statements)), Map.of(), 202);
            return await("/bank-runs", received);
        }

        private JsonNode reconcile(String posId, List<String> providerIds) throws Exception {
            return reconcile(POS_DATE, posId, providerIds);
        }

        private JsonNode reconcile(String businessDate, String posId, List<String> providerIds) throws Exception {
            String body = JSON.writeValueAsString(
                Map.of("businessDate", businessDate, "posImportId", posId, "providerImportIds", providerIds));
            var request = withCsrf("/runs").header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body));
            return await("/runs", json(send(request), 202));
        }

        private JsonNode await(String collection, JsonNode received) throws Exception {
            String path = collection + "/" + received.path("id").asText();
            long deadline = System.nanoTime() + JOB_TIMEOUT.toNanos();
            JsonNode current = json(get(path), 200);
            while (System.nanoTime() < deadline) {
                String status = current.path("run").path("status").asText(current.path("status").asText());
                if (status.equals("COMPLETED")) {
                    return current;
                }
                assertThat(status).as("%s: %s", path, current).isIn("QUEUED", "RUNNING");
                Thread.sleep(40);
                current = json(get(path), 200);
            }
            throw new AssertionError("Timed out waiting for " + path + ": " + current);
        }

        private HttpRequest.Builder decision(String caseId, String version, String reason) throws Exception {
            String body = JSON.writeValueAsString(Map.of("decision", "CLOSE", "reason", reason));
            return withCsrf("/cases/" + caseId + "/decisions").header("Content-Type", "application/json")
                .header("If-Match", version).POST(HttpRequest.BodyPublishers.ofString(body));
        }

        private HttpResponse<String> decide(String caseId, String version, String reason) throws Exception {
            return send(decision(caseId, version, reason));
        }

        private int decideTogether(String caseId, String version, String reason,
                                   CountDownLatch ready, CountDownLatch release) throws Exception {
            var request = decision(caseId, version, reason);
            ready.countDown();
            assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
            return send(request).statusCode();
        }

        private static String formValue(String boundary, String field, String value) {
            return "--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + field + "\"\r\n\r\n" + value + "\r\n";
        }
    }
}
