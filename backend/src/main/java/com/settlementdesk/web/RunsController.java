package com.settlementdesk.web;

import com.settlementdesk.batch.JobDispatcher;
import com.settlementdesk.reconciliation.RunService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping({"/api/v1/runs", "/api/v1/reconciliation-runs"})
public class RunsController {
    private final RunService service;
    private final JobDispatcher dispatcher;

    public RunsController(RunService service, JobDispatcher dispatcher) {
        this.service = service;
        this.dispatcher = dispatcher;
    }

    @PostMapping
    ResponseEntity<RunService.RunView> create(@RequestBody RunService.RunRequest request) {
        var result = service.create(request);
        return ResponseEntity.accepted().header("Location", "/api/v1/runs/" + result.id()).body(result);
    }

    @GetMapping
    ResponseEntity<List<RunService.RunView>> list(@RequestParam(defaultValue = "100") int limit,
                                  @RequestParam(defaultValue = "0") int offset) {
        int size = Limits.limit(limit);
        int start = Limits.offset(offset);
        return Limits.page(service.list(size + 1, start), size, start);
    }

    @GetMapping("/{id}")
    RunService.RunView get(@PathVariable UUID id) {
        return service.get(id);
    }

    @PostMapping("/{id}/retry")
    ResponseEntity<RunService.RunView> retry(@PathVariable UUID id) {
        service.get(id);
        dispatcher.retry(id);
        return ResponseEntity.accepted().body(service.get(id));
    }
}
