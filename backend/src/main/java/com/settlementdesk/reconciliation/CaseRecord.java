package com.settlementdesk.reconciliation;

import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.util.UUID;

@Entity
@Table(name = "review_case")
class CaseRecord {
    @Id
    private UUID id;
    @Version
    private long version;
    private String status;

    protected CaseRecord() {}

    long version() {
        return version;
    }

    String status() {
        return status;
    }

    void close() {
        status = "CLOSED";
    }
}
