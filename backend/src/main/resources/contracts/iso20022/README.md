# ISO 20022 schema provenance

The ISO 20022 registration authority maintains the [official Bank-to-Customer Cash Management catalogue](https://www.iso20022.org/iso-20022-message-definitions?search=Bank-to-Customer+Cash+Management). The `camt.053.001.14` entry in the 19 March 2026 message set identifies BankToCustomerStatementV14. This repository contains a snapshot for offline validation.

The direct catalogue download returned HTTP 403 during integration. The bundled bytes were retrieved from [the camt053 project's preserved XSD at commit 023f0c0](https://github.com/sebastienrousseau/camt053/blob/023f0c0cbfaef7142f9ec652ccfe57bb0f89748f/camt053/xsd/camt.053.001.14.xsd). The same project's XSD in its template folder had an identical SHA-256 fingerprint. The XSD header identifies its source as Standards Editor, 2 March 2026. SHA-256 `fdad51c5748d8b05056bb6dc140952e6c87ec749e63368df6834e4f36f9e6a9f`.

The [ISO 20022 terms of use](https://www.iso20022.org/terms-use) cover reproduction of the published material. The catalogue maintained by the registration authority is the source of current ISO 20022 message standards.
