# Settlement Desk

Settlement Desk, bir perakendecinin kasa tahsilatlarını ödeme sağlayıcısı raporları ve banka ekstreleriyle karşılaştıran bir mutabakat uygulamasıdır. Bir ödeme ilk hakediş raporunda görünmediğinde sistem farkı kaydeder. Sonraki raporda aynı işlem referansını bulursa yeni kanıtı vakaya ekler. Sağlayıcının bildirdiği hakedişin bankaya geçip geçmediği ayrı bir kontrol üzerinden takip edilir.

Demo verileri sentetiktir. Sağlayıcı ve banka servisleri yerelde çalışır. Örnek akış bir TRY hesabı, tek bir sağlayıcı ve sabit bir hakediş takvimi kullanır.

## Yerel kurulum

macOS üzerinde Java 25, PostgreSQL 18 ve Node.js gerekir. Proje CI’da Node.js 24 ile çalışır. SOAP ve .NET kaynaklarını da açmak için .NET 11 SDK’yı kurup `dotnet --version` komutunu kontrol edin.

İlk kurulumda PostgreSQL’i başlatın ve yerel demo hesabını oluşturun. Bu adım mevcut bir `settlement` veritabanıyla çalışıyorsanız atlanabilir.

```sh
brew services start postgresql@18
"$(brew --prefix postgresql@18)/bin/psql" -h 127.0.0.1 -d postgres
```

```sql
CREATE ROLE settlement LOGIN PASSWORD 'settlement-local-db';
CREATE DATABASE settlement OWNER settlement;
```

Proje kök dizininden ihtiyacınız olan modu açın.

| Komut | Açılan bileşenler |
| --- | --- |
| `./scripts/dev-local.sh` | Spring Boot, React ve yerel PostgreSQL. Kasa ve sağlayıcı CSV dosyaları ile banka CSV ve XML yüklemeleri kullanılabilir. |
| `./scripts/dev-local.sh --integrations` | Bunlara ek olarak Java SOAP sağlayıcısı ve ASP.NET Core banka servisi açılır. |
| `./scripts/dev-local.sh --aspire` | Entegrasyon servisleriyle birlikte Aspire 17 paneli açılır. İlk çalıştırmada Aspire CLI npm üzerinden alınır. |

Arayüz [127.0.0.1:5173](http://127.0.0.1:5173) adresindedir. Aspire için terminaldeki giriş bağlantısını kullanın. `sddev` kısayolunu tanımladıysanız aynı seçenekleri bu komutla kullanabilirsiniz.

| Yerel demo hesabı | Varsayılan parola | Kullanım |
| --- | --- | --- |
| `operator` | `settlement-local-operator` | Dosya yükleme, kaynak servislerden rapor çekme ve mutabakat çalıştırma |
| `reviewer` | `settlement-local-reviewer` | Kanıt inceleme, gerekçeli vaka kapatma ve başarısız işi yeniden sıraya alma |

### Docker Compose ile çalıştırma

```sh
cp .env.example .env
docker compose up --build --wait
```

Arayüzü [127.0.0.1:8080](http://127.0.0.1:8080) adresinden açın. SOAP ve .NET kaynaklarını da başlatmak için entegrasyon profilini kullanın.

```sh
APP_INTEGRATION_SOAP_URL=http://legacy-soap:8081/ws \
APP_INTEGRATION_BANK_URL=http://bank-rest:5080 \
docker compose --profile integrations up --build --wait
```

`docker compose down` sonrasında PostgreSQL verisi ve ham dosyalar kalıcı birimlerde saklanır. [Kurulum ve işletim ayrıntıları](docs/operations.md)

## Örnek senaryolar

### 750 TL farkın sonraki sağlayıcı raporunda bulunması

1. `operator` ile giriş yapın. **Dosya yükleme** bölümünde [kasa CSV’sini](samples/golden/pos-2026-12-01.csv) **01.12.2026** tarihiyle, [ilk sağlayıcı raporunu](samples/golden/provider-2026-12-02.csv) **02.12.2026** tarihiyle içe aktarın. Sağlayıcı raporunu SOAP üzerinden de alabilirsiniz.
2. **Yeni mutabakat** açın. İş günü **01.12.2026** olsun. Kasa kaydını ve yalnızca ilk sağlayıcı raporunu seçin. Beklenen net hakediş **95.500 TL**, bildirilen hakediş **94.750 TL**. `ODEME-4821` referansı için **750 TL** fark oluşur.
3. [İkinci sağlayıcı raporunu](samples/golden/provider-2026-12-03.csv) **03.12.2026** tarihiyle ekleyin ve aynı iş günü için iki sağlayıcı raporuyla yeniden çalıştırın. Sistem aynı işlem referansını sonraki raporda bulur. İlk çalıştırmanın sonucu işlem geçmişinde görüntülenebilir.
4. `reviewer` ile vaka ayrıntısını açın, kaynak satırını kontrol edin ve gerekçe yazarak vakayı kapatın. [Beklenen örnek sonuçlar](samples/golden/expected.json)

### Bankadaki 250 TL fark ve ISO 20022 ekstresi

Bu akışta **Banka doğrulaması** altında hep **02.12.2026 sağlayıcı raporunu** seçin. Bu rapor `HAKEDIS-20261202` referanslı **94.750 TL** hakedişi bildirir. Her kontrolde bir gün için tek ekstre sürümü seçilir.

| Banka kontrolüne dahil edilen dosyalar | Beklenen sonuç |
| --- | --- |
| Yalnızca [02.12 boş XML ekstresi](samples/camt053/bank-2026-12-02.xml) | **Ekstre bekleniyor**. 02.12 dosyası geçerli ve 0 hareketli. 03.12 kapsamı henüz gelmedi. |
| 02.12 boş XML + [03.12 fark içeren CSV](samples/bank/bank-2026-12-03-mismatch.csv) | **Banka tutarı farklı**. Banka **94.500 TL** bildirdiği için banka kuyruğunda **250 TL** fark açılır. |
| 02.12 boş XML + [03.12 referanssız XML](samples/camt053/bank-2026-12-03-unreferenced.xml) | **Banka referansı incelenmeli**. Eşit tutarlı hareket inceleme adayı olarak gösterilir. |
| 02.12 boş XML + [03.12 doğru XML](samples/camt053/bank-2026-12-03.xml) | **Bankada doğrulandı**. Banka tutarı **94.750 TL**, fark **0 TL** ve kanıt **XML hareketi 1**. |

XML dosyalarını eklerken **Ekstre kaynağı → ISO 20022 camt.053 XML** seçin. [Bakiyesi hatalı örnek](samples/camt053/bank-2026-12-03-invalid-balance.xml), kapanış bakiyesi kontrolünde reddedilir ve banka kontrolüne seçilemez. Aynı dosya tekrar yüklendiğinde önceki içe aktarma sonucu açılır.

Doğru ekstreyi [CSV olarak](samples/bank/bank-2026-12-03.csv) yüklemek veya **.NET banka servisi** üzerinden çekmek de mümkündür. Vakanın son bulgusu **Kanıt bulundu** durumuna geldiğinde `reviewer` banka incelemesini gerekçeyle kapatabilir. [Banka karar kuralları ve diğer dosya senaryoları](docs/bank-verification.md)

### Aspire’da ekstre isteğini izleme

1. Uygulamayı `--aspire` ile açın. **Banka doğrulaması** üzerinden **.NET banka servisi** kaynağını seçip **03.12.2026** ekstresini çekin.
2. Aspire’da **İzlemeler** ekranını açın ve `bank-statement` terimini arayın. İlk çekim kaydında Spring’in HTTP çağrısı, .NET servisinin yanıtı ve `settlement.bank.work` adımı birlikte görünür.
3. `settlement.work.queue_ms` arka plan işinin sırada geçirdiği süreyi, işlem adımının süresi ise işin çalışma süresini gösterir. Aynı dosya yeniden çekildiğinde mevcut iş kaydı kullanılır.
4. Banka servisindeki gecikmeyi görünür kılmak için uygulamayı `BankDemo__ResponseDelayMs=1250 ./scripts/dev-local.sh --aspire` ile başlatabilirsiniz. [Aspire kullanım adımları](docs/operations.md#inspect-bank-requests-in-aspire)

## Mimari

```mermaid
flowchart LR
    UI["React arayüzü"] --> API["Spring Boot API"]
    SOAP["Java SOAP sağlayıcısı"] <-->|"WSDL ve XSD"| API
    BANK["ASP.NET Core banka servisi"] <-->|"REST ve OpenAPI"| API
    API --> DB["PostgreSQL"]
    API --> RAW["Ham CSV ve XML dosyaları"]
    DB --> BATCH["Spring Batch"]
    RAW --> BATCH
    BATCH --> DB
    API -.->|"OpenTelemetry"| ASP["Aspire 17"]
    BANK -.->|"OpenTelemetry"| ASP
```

| Dizin | Sorumluluk |
| --- | --- |
| `backend/` | Java 25 ve Spring Boot API, Spring Security oturumları, Spring Batch kuyruğu, Flyway geçişleri ve PostgreSQL kalıcılığı |
| `frontend/` | React, TypeScript ve Vite ile dosya yükleme, mutabakat, banka doğrulaması ve vaka ekranları |
| `legacy-soap/` | WSDL ve XSD sözleşmesi üzerinden örnek sağlayıcı raporları sunan Spring Web Services uygulaması |
| `bank-rest/` | .NET 11 banka ekstresi API’si ve OpenAPI 3.2 sözleşme testleri |
| `samples/` | Kasa, sağlayıcı, banka CSV ve camt.053 XML örnekleri ile yük testi üreticisi |

İçe aktarma önce dosyayı ve iş kaydını saklar. Dosya özeti birebir tekrarları belirler, hareket kimliği farklı dosyalarda aynı banka kaydının tekrar yazılmasını engeller. XML işleyicisi `camt.053.001.14` şemasını yerelde uygular, özgün dosyayı korur ve kanıtı dosyadaki hareket sırasıyla ilişkilendirir. Tutarlar tam sayı kuruş olarak işlenir.

Mutabakat çalıştırmaları seçili kaynakların kimliklerini saklar. Böylece sonraki bir rapor vakaya kanıt eklediğinde önceki çalıştırma kendi sonucuyla kalır. Vaka kararlarında kullanıcının gerekçesi, kimliği ve karar zamanı kaydedilir. Sürüm kontrolü, iki incelemecinin aynı vaka sürümünü eşzamanlı kapatmasını engeller.

Entegrasyon modu yerelde SOAP sözleşmesini [8081/ws/settlement.wsdl](http://127.0.0.1:8081/ws/settlement.wsdl), banka REST sözleşmesini [5080/openapi/v1.json](http://127.0.0.1:5080/openapi/v1.json) adresinde sunar. [ISO şemasının sürümü ve kaynağı](backend/src/main/resources/contracts/iso20022/README.md)

## Testler

- **Java ve PostgreSQL.** Ayrı bir test veritabanının JDBC adresini `SETTLEMENT_TEST_JDBC_URL` ile verin. Gerekirse `SETTLEMENT_TEST_DB_USERNAME` ve `SETTLEMENT_TEST_DB_PASSWORD` değerlerini ayarlayıp `backend/` altında `./mvnw verify` çalıştırın.
- **.NET.** `bank-rest/` altında `dotnet test SettlementDesk.Bank.Tests` çalıştırın.
- **React.** `frontend/` altında `npm ci`, `npm run lint`, `npm run test` ve `npm run build` çalıştırın.
- **Tarayıcı testi.** Servisleri temiz bir demo veritabanıyla başlatın. `frontend/` altında bir kez `npx playwright install chromium` çalıştırın. Ardından `SETTLEMENT_E2E_INTEGRATIONS=1 PLAYWRIGHT_BASE_URL=http://127.0.0.1:5173 npm run test:e2e` komutunu kullanın. Docker ile varsayılan adres 8080 portudur.

[GitHub Actions iş akışı](.github/workflows/ci.yml) · [Test ve kurtarma adımları](docs/operations.md) · [Yerel performans ölçümleri](docs/benchmark-results.md)

[Kubernetes CI laboratuvarı](docs/kubernetes-ci.md)
