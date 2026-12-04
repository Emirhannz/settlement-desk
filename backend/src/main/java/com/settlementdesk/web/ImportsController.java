package com.settlementdesk.web;

import com.settlementdesk.batch.JobDispatcher;
import com.settlementdesk.ingestion.ImportService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/imports")
public class ImportsController {
    private final ImportService service;
    private final JobDispatcher dispatcher;

    public ImportsController(ImportService service, JobDispatcher dispatcher) {
        this.service = service;
        this.dispatcher = dispatcher;
    }

    @PostMapping
    ResponseEntity<ImportService.ImportView> upload(@RequestParam String source, @RequestParam LocalDate reportDate,
                                                     @RequestParam MultipartFile file) throws IOException {
        return imported(service.upload(source, reportDate, file));
    }

    static ResponseEntity<ImportService.ImportView> imported(ImportService.Submission submission) {
        return ResponseEntity.accepted().header("Location", "/api/v1/imports/" + submission.view().id())
            .header("X-Import-Reused", Boolean.toString(submission.reused())).body(submission.view());
    }

    @GetMapping
    ResponseEntity<List<ImportService.ImportView>> list(@RequestParam(defaultValue = "100") int limit,
                                        @RequestParam(defaultValue = "0") int offset) {
        int size = Limits.limit(limit);
        int start = Limits.offset(offset);
        return Limits.page(service.list(size + 1, start), size, start);
    }

    @GetMapping("/{id}")
    ImportService.ImportView get(@PathVariable UUID id) {
        return service.get(id);
    }

    @GetMapping("/{id}/errors")
    ResponseEntity<List<ImportService.RowError>> errors(@PathVariable UUID id, @RequestParam(defaultValue = "100") int limit,
                                       @RequestParam(defaultValue = "0") int offset) {
        int size = Limits.limit(limit);
        int start = Limits.offset(offset);
        return Limits.page(service.errors(id, size + 1, start), size, start);
    }

    @PostMapping("/{id}/retry")
    ResponseEntity<ImportService.ImportView> retry(@PathVariable UUID id) {
        service.get(id);
        dispatcher.retry(id);
        return ResponseEntity.accepted().body(service.get(id));
    }
}
