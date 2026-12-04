package com.settlementdesk.batch;

import com.settlementdesk.banking.BankChecks;
import com.settlementdesk.banking.BankStatements;
import com.settlementdesk.ingestion.CsvContract;
import com.settlementdesk.ingestion.ImportService;
import com.settlementdesk.ingestion.ImportWriter;
import com.settlementdesk.ingestion.RawFileStore;
import com.settlementdesk.reconciliation.ReconciliationEngine;
import jakarta.persistence.EntityManagerFactory;
import org.springframework.batch.core.configuration.annotation.EnableBatchProcessing;
import org.springframework.batch.core.configuration.annotation.EnableJdbcJobRepository;
import org.springframework.batch.core.configuration.annotation.StepScope;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.infrastructure.item.file.FlatFileItemReader;
import org.springframework.batch.infrastructure.item.file.builder.FlatFileItemReaderBuilder;
import org.springframework.batch.infrastructure.repeat.RepeatStatus;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;

import javax.sql.DataSource;
import java.util.UUID;

@Configuration
@EnableBatchProcessing
@EnableJdbcJobRepository(dataSourceRef = "dataSource", transactionManagerRef = "batchTx")
class Jobs {
    @Bean
    @Primary
    PlatformTransactionManager transactionManager(EntityManagerFactory entityManagerFactory) {
        return new JpaTransactionManager(entityManagerFactory);
    }

    @Bean
    JdbcTransactionManager batchTx(DataSource dataSource) {
        return new JdbcTransactionManager(dataSource);
    }

    @Bean
    Job importJob(JobRepository repository, @Qualifier("stageImport") Step stage,
                  @Qualifier("publishImport") Step publish) {
        return new JobBuilder("importJob", repository).start(stage).next(publish).build();
    }

    @Bean
    Job reconciliationJob(JobRepository repository, @Qualifier("calculateReconciliation") Step calculate,
                          @Qualifier("publishReconciliation") Step publish) {
        return new JobBuilder("reconciliationJob", repository).start(calculate).next(publish).build();
    }

    @Bean
    @StepScope
    FlatFileItemReader<CsvContract.StageRow> settlementReader(
            @Value("#{jobParameters['workId']}") String workId, ImportService imports,
            RawFileStore files, CsvContract contract) {
        UUID id = UUID.fromString(workId);
        String source = imports.get(id).source();
        return new FlatFileItemReaderBuilder<CsvContract.StageRow>()
            .name("settlementCsvReader")
            .resource(new FileSystemResource(files.resolve(id)))
            .linesToSkip(1)
            .maxItemCount(CsvContract.MAX_DATA_ROWS + 1)
            .comments(new String[0])
            .lineMapper((text, lineNumber) -> contract.parse(source, lineNumber, text))
            .build();
    }

    @Bean
    @StepScope
    org.springframework.batch.infrastructure.item.ItemWriter<CsvContract.StageRow> settlementWriter(
            @Value("#{jobParameters['workId']}") String workId, ImportWriter writer) {
        UUID id = UUID.fromString(workId);
        return items -> writer.stage(id, items.getItems());
    }

    @Bean
    Step stageImport(JobRepository repo, @Qualifier("batchTx") JdbcTransactionManager tx,
                     @Value("${app.chunk-size}") int chunkSize,
                     FlatFileItemReader<CsvContract.StageRow> settlementReader,
                     org.springframework.batch.infrastructure.item.ItemWriter<CsvContract.StageRow> settlementWriter) {
        return new StepBuilder("stageImport", repo)
            .<CsvContract.StageRow, CsvContract.StageRow>chunk(chunkSize)
            .transactionManager(tx)
            .reader(settlementReader)
            .writer(settlementWriter)
            .build();
    }

    @Bean
    Step publishImport(JobRepository repo, @Qualifier("batchTx") JdbcTransactionManager tx, ImportWriter writer) {
        return new StepBuilder("publishImport", repo).tasklet((contribution, context) -> {
            writer.publish(workId(context.getStepContext().getJobParameters().get("workId")));
            return RepeatStatus.FINISHED;
        }, tx).build();
    }

    @Bean
    Step calculateReconciliation(JobRepository repo, @Qualifier("batchTx") JdbcTransactionManager tx,
                                 ReconciliationEngine engine) {
        return new StepBuilder("calculateReconciliation", repo).tasklet((contribution, context) -> {
            engine.calculate(workId(context.getStepContext().getJobParameters().get("workId")));
            return RepeatStatus.FINISHED;
        }, tx).build();
    }

    @Bean
    Step publishReconciliation(JobRepository repo, @Qualifier("batchTx") JdbcTransactionManager tx,
                               ReconciliationEngine engine) {
        return new StepBuilder("publishReconciliation", repo).tasklet((contribution, context) -> {
            engine.publish(workId(context.getStepContext().getJobParameters().get("workId")));
            return RepeatStatus.FINISHED;
        }, tx).build();
    }

    @Bean
    Job bankImportJob(JobRepository repo, @Qualifier("batchTx") JdbcTransactionManager tx, BankStatements statements) {
        var step = new StepBuilder("processBankImport", repo).tasklet((contribution, context) -> {
            statements.process(workId(context.getStepContext().getJobParameters().get("workId")));
            return RepeatStatus.FINISHED;
        }, tx).build();
        return new JobBuilder("bankImportJob", repo).start(step).build();
    }

    @Bean
    Job bankReconciliationJob(JobRepository repo, @Qualifier("batchTx") JdbcTransactionManager tx, BankChecks checks) {
        var step = new StepBuilder("processBankCheck", repo).tasklet((contribution, context) -> {
            checks.process(workId(context.getStepContext().getJobParameters().get("workId")));
            return RepeatStatus.FINISHED;
        }, tx).build();
        return new JobBuilder("bankReconciliationJob", repo).start(step).build();
    }

    private static UUID workId(Object parameter) {
        return UUID.fromString(parameter.toString());
    }
}
