package com.settlementdesk.batch;

import com.settlementdesk.telemetry.WorkTracing;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.opentelemetry.api.trace.StatusCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.util.UUID;

@Component
public class JobDispatcher {
    private static final Logger LOG = LoggerFactory.getLogger(JobDispatcher.class);
    private final JdbcClient sql;
    private final JobRepository jobs;
    private final JobOperator operator;
    private final Job importJob;
    private final Job reconciliationJob;
    private final Job bankImportJob;
    private final Job bankReconciliationJob;
    private final MeterRegistry meters;
    private final WorkTracing tracing;
    private volatile boolean ready;

    public JobDispatcher(JdbcClient sql, JobRepository jobs, JobOperator operator,
                         @Qualifier("importJob") Job importJob,
                         @Qualifier("reconciliationJob") Job reconciliationJob,
                         @Qualifier("bankImportJob") Job bankImportJob,
                         @Qualifier("bankReconciliationJob") Job bankReconciliationJob, MeterRegistry meters,
                         WorkTracing tracing) {
        this.sql = sql;
        this.jobs = jobs;
        this.operator = operator;
        this.importJob = importJob;
        this.reconciliationJob = reconciliationJob;
        this.bankImportJob = bankImportJob;
        this.bankReconciliationJob = bankReconciliationJob;
        this.meters = meters;
        this.tracing = tracing;
    }

    @EventListener(ApplicationReadyEvent.class)
    void inspectPreviousProcess() {
        var abandoned = sql.sql("SELECT id, kind, traceparent, 0::bigint AS queue_millis FROM work_item WHERE status = 'RUNNING'")
            .query(Work.class).list();
        for (var work : abandoned) {
            JobExecution latest = latest(work);
            if (latest != null && latest.getStatus() == BatchStatus.COMPLETED) {
                setStatus(work.id(), "COMPLETED", null);
            } else {
                setStatus(work.id(), "RECOVERY_REQUIRED", "Önceki işleyici kesildi. Yeniden başlatabilirsiniz.");
                meters.counter("settlement.jobs.recovery.required", "kind", work.kind()).increment();
            }
        }
        ready = true;
    }

    @Scheduled(fixedDelayString = "${app.worker-delay}")
    void dispatch() {
        if (!ready) {
            return;
        }
        // The backend is deployed as one worker replica. The atomic claim also protects overlapping dispatch calls.
        sql.sql("""
            WITH next AS (
              SELECT id, updated_at AS enqueued_at FROM work_item WHERE status = 'QUEUED'
              ORDER BY created_at,id FOR UPDATE SKIP LOCKED LIMIT 1
            )
            UPDATE work_item w SET status = 'RUNNING', updated_at = clock_timestamp(), error = NULL
            FROM next WHERE next.id = w.id
            RETURNING w.id,w.kind,w.traceparent,
                (extract(epoch FROM w.updated_at - next.enqueued_at) * 1000)::bigint AS queue_millis
            """).query(Work.class).optional().ifPresent(this::execute);
    }

    public void retry(UUID id) {
        int changed = sql.sql("""
            UPDATE work_item SET status = 'QUEUED', updated_at = clock_timestamp(), error = NULL
            WHERE id = :id AND status IN ('RECOVERY_REQUIRED','FAILED')
            """).param("id", id).update();
        if (changed != 1) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Bu iş şu anda yeniden başlatılamaz.");
        }
    }

    private void execute(Work work) {
        Timer.Sample sample = Timer.start(meters);
        String outcome = "FAILED";
        var span = tracing.start(work.id(), work.kind(), work.traceparent(), work.queueMillis());
        try (var scope = span.makeCurrent()) {
            JobExecution previous = latest(work);
            if (previous == null) {
                operator.start(job(work), parameters(work.id()));
            } else if (previous.getStatus() != BatchStatus.COMPLETED) {
                if (previous.getStatus().isRunning()) {
                    previous = operator.recover(previous);
                }
                operator.restart(previous);
            }

            JobExecution result = latest(work);
            if (result != null && result.getStatus() == BatchStatus.COMPLETED) {
                setStatus(work.id(), "COMPLETED", null);
                outcome = "COMPLETED";
            } else {
                String message = "İş tamamlanamadı. Kaynağı ve iş günlüklerini kontrol edin.";
                if (result != null && result.getAllFailureExceptions().stream()
                        .anyMatch(ex -> ex instanceof IllegalArgumentException)) {
                    message = "Kaynak veri sözleşmesi doğrulanamadı.";
                }
                setStatus(work.id(), "FAILED", message);
            }
        } catch (Exception ex) {
            LOG.error("Work {} could not execute", work.id(), ex);
            setStatus(work.id(), "FAILED", "İş tamamlanamadı. Kaynağı ve iş günlüklerini kontrol edin.");
        } finally {
            span.setAttribute("settlement.work.outcome", outcome);
            if ("FAILED".equals(outcome)) span.setStatus(StatusCode.ERROR);
            span.end();
            sample.stop(meters.timer("settlement.jobs.duration", "kind", work.kind(), "outcome", outcome));
            meters.counter("settlement.jobs.results", "kind", work.kind(), "outcome", outcome).increment();
        }
        if ("COMPLETED".equals(outcome) && "IMPORT".equals(work.kind())) {
            recordImportRows(work.id());
        }
    }

    private void recordImportRows(UUID id) {
        try {
            var counts = sql.sql("""
                SELECT total_rows, accepted_rows, rejected_rows, duplicate_rows
                FROM source_import WHERE id = :id
                """).param("id", id).query(ImportCounts.class).single();
            meters.counter("settlement.import.rows", "outcome", "ACCEPTED").increment(counts.acceptedRows());
            meters.counter("settlement.import.rows", "outcome", "REJECTED").increment(counts.rejectedRows());
            meters.counter("settlement.import.rows", "outcome", "DUPLICATE").increment(counts.duplicateRows());
            int quarantined = counts.totalRows() - counts.acceptedRows() - counts.rejectedRows() - counts.duplicateRows();
            meters.counter("settlement.import.rows", "outcome", "QUARANTINED").increment(quarantined);
        } catch (RuntimeException ex) {
            // Telemetry is best effort once the persisted job is already complete.
            LOG.warn("Could not record import metrics for {}", id, ex);
        }
    }

    private JobExecution latest(Work work) {
        return jobs.getLastJobExecution(job(work).getName(), parameters(work.id()));
    }

    private org.springframework.batch.core.job.parameters.JobParameters parameters(UUID id) {
        return new JobParametersBuilder().addString("workId", id.toString(), true).toJobParameters();
    }

    private Job job(Work work) {
        return switch (work.kind()) {
            case "IMPORT" -> importJob;
            case "RECONCILIATION" -> reconciliationJob;
            case "BANK_IMPORT" -> bankImportJob;
            case "BANK_RECONCILIATION" -> bankReconciliationJob;
            default -> throw new IllegalArgumentException("Unknown job type " + work.kind());
        };
    }

    private void setStatus(UUID id, String status, String error) {
        sql.sql("""
            UPDATE work_item SET status = :status, updated_at = clock_timestamp(), error = :error
            WHERE id = :id
            """).param("id", id).param("status", status).param("error", error).update();
    }

    record Work(UUID id, String kind, String traceparent, long queueMillis) {}
    record ImportCounts(int totalRows, int acceptedRows, int rejectedRows, int duplicateRows) {}
}
