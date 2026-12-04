package com.settlementdesk.web;

import com.settlementdesk.banking.BankChecks;
import com.settlementdesk.banking.BankStatements;
import com.settlementdesk.batch.JobDispatcher;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
public class BankController {
    private final BankStatements statements;
    private final BankChecks checks;
    private final JobDispatcher jobs;

    public BankController(BankStatements statements, BankChecks checks, JobDispatcher jobs) {
        this.statements = statements;
        this.checks = checks;
        this.jobs = jobs;
    }

    @PostMapping("/bank-imports")
    ResponseEntity<BankStatements.View> upload(@RequestParam LocalDate statementDate, @RequestParam MultipartFile file,
                                                @RequestParam(defaultValue = "CSV") String format)
            throws IOException {
        return imported(statements.upload(statementDate, file, format));
    }

    static ResponseEntity<BankStatements.View> imported(BankStatements.Submission submission) {
        return ResponseEntity.accepted().header("Location", "/api/v1/bank-imports/" + submission.view().id())
            .header("X-Import-Reused", Boolean.toString(submission.reused())).body(submission.view());
    }

    @GetMapping("/bank-imports")
    ResponseEntity<List<BankStatements.View>> statements(@RequestParam(defaultValue = "50") int limit,
                                                          @RequestParam(defaultValue = "0") int offset) {
        int size = Limits.limit(limit), start = Limits.offset(offset);
        return Limits.page(statements.list(size + 1, start), size, start);
    }

    @GetMapping("/bank-imports/{id}")
    BankStatements.View statement(@PathVariable UUID id) {
        return statements.get(id);
    }

    @PostMapping("/bank-imports/{id}/retry")
    ResponseEntity<BankStatements.View> retryImport(@PathVariable UUID id) {
        statements.get(id);
        jobs.retry(id);
        return ResponseEntity.accepted().body(statements.get(id));
    }

    @PostMapping("/bank-runs")
    ResponseEntity<BankChecks.RunView> start(@RequestBody RunRequest request) {
        var view = checks.start(request.providerImportId(), request.statementIds());
        return ResponseEntity.accepted().header("Location", "/api/v1/bank-runs/" + view.id()).body(view);
    }

    @GetMapping("/bank-runs")
    ResponseEntity<List<BankChecks.RunView>> runs(@RequestParam(defaultValue = "50") int limit,
                                                  @RequestParam(defaultValue = "0") int offset) {
        int size = Limits.limit(limit), start = Limits.offset(offset);
        return Limits.page(checks.runs(size + 1, start), size, start);
    }

    @GetMapping("/bank-runs/{id}")
    RunDetail run(@PathVariable UUID id) {
        var view = checks.get(id);
        List<BankChecks.Evidence> evidence = "COMPLETED".equals(view.status()) ? checks.evidence(id) : List.of();
        return new RunDetail(view, evidence, checks.scope(id));
    }

    @PostMapping("/bank-runs/{id}/retry")
    ResponseEntity<BankChecks.RunView> retryRun(@PathVariable UUID id) {
        checks.get(id);
        jobs.retry(id);
        return ResponseEntity.accepted().body(checks.get(id));
    }

    @GetMapping("/bank-cases")
    ResponseEntity<List<BankChecks.CaseView>> cases(@RequestParam(defaultValue = "50") int limit,
                                                    @RequestParam(defaultValue = "0") int offset) {
        int size = Limits.limit(limit), start = Limits.offset(offset);
        return Limits.page(checks.cases(size + 1, start), size, start);
    }

    @GetMapping("/bank-cases/{id}")
    ResponseEntity<BankChecks.CaseDetail> caseDetail(@PathVariable UUID id) {
        var detail = checks.caseDetail(id);
        return ResponseEntity.ok().eTag("\"" + detail.item().version() + "\"").body(detail);
    }

    @PostMapping("/bank-cases/{id}/decisions")
    BankChecks.CaseDetail close(@PathVariable UUID id, @RequestHeader(value = "If-Match", required = false) String tag,
                                @RequestBody Decision decision, Authentication auth) {
        if (tag == null) throw new ResponseStatusException(HttpStatus.PRECONDITION_REQUIRED, "Vaka sürümü gerekli.");
        if (!tag.matches("\"[0-9]{1,18}\"")) throw new IllegalArgumentException("Vaka sürümü geçersiz.");
        return checks.close(id, Long.parseLong(tag.substring(1, tag.length() - 1)), decision.reason(), auth.getName());
    }

    record RunRequest(UUID providerImportId, List<UUID> statementIds) {}
    record RunDetail(BankChecks.RunView run, List<BankChecks.Evidence> evidence, List<BankChecks.StatementScope> statements) {}
    record Decision(String reason) {}
}
