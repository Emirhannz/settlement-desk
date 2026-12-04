package com.settlementdesk.web;

import com.settlementdesk.reconciliation.CaseService;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.security.Principal;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping({"/api/v1/cases", "/api/v1/review-cases"})
public class CasesController {
    private final CaseService cases;

    public CasesController(CaseService cases) {
        this.cases = cases;
    }

    @GetMapping
    ResponseEntity<List<CaseService.CaseView>> list(@RequestParam(required = false) UUID runId,
                                                   @RequestParam(required = false) String status,
                                                   @RequestParam(required = false) String branch,
                                                   @RequestParam(defaultValue = "100") int limit,
                                                   @RequestParam(defaultValue = "0") int offset) {
        int size = Limits.limit(limit);
        int start = Limits.offset(offset);
        return Limits.page(cases.list(runId, status, branch, size + 1, start), size, start);
    }

    @GetMapping("/{id}")
    ResponseEntity<CaseService.CaseView> get(@PathVariable UUID id) {
        return withVersion(cases.get(id));
    }

    @PostMapping("/{id}/decisions")
    ResponseEntity<CaseService.CaseView> decide(@PathVariable UUID id,
            @RequestHeader(name = HttpHeaders.IF_MATCH, required = false) String match,
            @RequestBody CaseService.Decision decision, Principal user) {
        if (match == null) {
            throw new ResponseStatusException(HttpStatus.PRECONDITION_REQUIRED, "If-Match zorunludur.");
        }
        if (!match.matches("\"[0-9]{1,18}\"")) {
            throw new IllegalArgumentException("If-Match bir vaka sürümü içermeli.");
        }
        return withVersion(cases.decide(id, Long.parseLong(match.substring(1, match.length() - 1)),
            decision, user.getName()));
    }

    private ResponseEntity<CaseService.CaseView> withVersion(CaseService.CaseView value) {
        return ResponseEntity.ok().eTag("\"" + value.version() + "\"").body(value);
    }
}
