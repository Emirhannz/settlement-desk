# Kubernetes doğrulaması

`kubernetes-ci` dalına yapılan her push, GitHub Actions üzerinde tek düğümlü geçici bir kind kümesi açar. Runner, mevcut Docker Compose tanımından uygulama imajlarını derler ve kümeye yükler. Mac üzerinde Docker ya da Kubernetes kurulumu gerekmez. Yerel geliştirme ve mevcut CI komutları aynı şekilde kullanılabilir. [kind belgeleri](https://kind.sigs.k8s.io/)

## Kümede çalışan bileşenler

| Bileşen | Kubernetes kaynağı |
| --- | --- |
| React ve Nginx | Arayüzü sunan Deployment ve küme içi Service |
| Spring Boot | Mutabakat API’si ve batch işleyicisi için tek kopyalı Deployment ve küme içi Service |
| Java SOAP ve ASP.NET Core | Sağlayıcı ve banka raporlarını sunan ayrı Deployment ve Service’ler |
| PostgreSQL | Kendi kalıcı disk talebi olan StatefulSet |
| Ham içe aktarma dosyaları | Backend Pod’undan bağımsız `raw-imports` disk talebi |

Manifestler `deploy/kubernetes/ci` altında Kustomize ile birlikte uygulanır. GitHub Actions, sentetik demo parolalarını `.env.example` üzerinden bir Kubernetes Secret’a yükler. Tarayıcı testleri arayüze runner’ın kendi loopback adresine açılan port üzerinden erişir. Test sonunda kind kümesi ile test verileri silinir.

Spring işleyicisinin başlangıçta yaptığı kurtarma işlemi, önceki işleyicinin durmuş olmasını varsayar. Bu nedenle backend bir kopyayla ve `Recreate` stratejisiyle çalışır. Değişim sırasında kısa kesinti olur. Oturumlar backend belleğinde tutulduğu için doğrulama betiği yeni Pod’a tekrar giriş yapar. [Kubernetes Deployment belgeleri](https://kubernetes.io/docs/concepts/workloads/controllers/deployment/#recreate-deployment)

## Sonuçları kontrol etme

1. GitHub’da **Actions → Kubernetes CI lab** bölümünden `kubernetes-ci` dalının son çalıştırmasını açın.
2. **Load images and deploy the isolated test application** adımında Pod’ların hazır olduğunu ve iki kalıcı disk talebinin `Bound` durumuna geçtiğini kontrol edin.
3. **Test the UI and verify persistence after backend Pod replacement** adımında dört Playwright senaryosuna bakın. Testler 750 TL farkın sonraki sağlayıcı raporunda izlenmesini, hatalı CSV ve tekrar yükleme akışını, SOAP ve .NET entegrasyonlarını ve camt.053 ekstre kontrolünü kapsar.
4. Aynı adımda `scripts/verify_kubernetes_recovery.py`, 750 TL’lik ilk mutabakatı ve orijinal kasa CSV’sinin SHA-256 özetini alır. Backend’i yeniden başlatır ve yeni Pod kimliğini doğrular. Ardından kayıtları aynı kimliklerle okur, ham dosyanın özetini karşılaştırır ve tekrar yüklemede aynı içe aktarma kaydının döndüğünü kontrol eder.
5. Başarılı koşuda özet **Summary** bölümünde görünür. Bir adım başarısız olursa **Artifacts → kubernetes-test-diagnostics** altında küme olayları, Pod durumları, servis günlükleri ve varsa tarayıcı izleri bulunur.

Bu laboratuvar, tamamlanmış kayıtların backend Pod değişiminden sonra okunmasını test eder. Kapsam tek düğüm ve sentetik veridir. Yük altında ölçekleme, kesintisiz güncelleme ve küme kaybından kurtarma ayrı test senaryoları gerektirir.
