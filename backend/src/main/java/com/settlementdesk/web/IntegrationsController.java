package com.settlementdesk.web;

import com.settlementdesk.banking.BankStatements;
import com.settlementdesk.ingestion.ImportService;
import com.settlementdesk.integrations.BankRest;
import com.settlementdesk.integrations.ProviderSoap;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.time.LocalDate;

@RestController
@RequestMapping("/api/v1/integrations")
public class IntegrationsController {
    private final ProviderSoap provider;
    private final BankRest bank;

    public IntegrationsController(ProviderSoap provider, BankRest bank) {
        this.provider = provider;
        this.bank = bank;
    }

    @GetMapping
    Capabilities capabilities() {
        return new Capabilities(provider.enabled(), bank.enabled());
    }

    @PostMapping("/provider-report")
    ResponseEntity<ImportService.ImportView> provider(@RequestBody DateRequest request) throws IOException {
        return ImportsController.imported(provider.pull(date(request)));
    }

    @PostMapping("/bank-statement")
    ResponseEntity<BankStatements.View> bank(@RequestBody DateRequest request) throws IOException {
        return BankController.imported(bank.pull(date(request)));
    }

    private LocalDate date(DateRequest request) {
        if (request.date() == null || request.date().getYear() < 1 || request.date().getYear() > 9999) {
            throw new IllegalArgumentException("Geçerli bir rapor tarihi seçin.");
        }
        return request.date();
    }

    record DateRequest(LocalDate date) {}
    record Capabilities(boolean soap, boolean bankRest) {}
}
