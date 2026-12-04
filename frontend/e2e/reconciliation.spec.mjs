import { expect, test } from '@playwright/test';
import { fileURLToPath } from 'node:url';

const pos = 'pos-2026-12-01.csv';
const first = 'provider-2026-12-02.csv';
const later = 'provider-2026-12-03.csv';
const fixture = (filename) => fileURLToPath(new URL('../../samples/golden/' + filename, import.meta.url));

async function login(page, username) {
  await page.goto('/');
  await page.getByLabel('Kullanıcı adı').fill(username);
  await page.getByLabel('Parola').fill((username === 'operator'
    ? process.env.APP_OPERATOR_PASSWORD : process.env.APP_REVIEWER_PASSWORD) || 'settlement-local-' + username);
  await page.getByRole('button', { name: 'Oturum aç' }).click();
  await expect(page.getByRole('heading', { name: 'Oturum aç' })).toBeHidden();
}

async function upload(page, file, source, date) {
  await page.goto('/imports');
  await page.getByLabel('Kaynak', { exact: true }).selectOption(source);
  await page.getByLabel('Rapor tarihi').fill(date);
  await page.locator('input[type=file]').setInputFiles(fixture(file));
  await page.getByRole('button', { name: 'Dosyayı yükle' }).click();
  await page.waitForURL(/\/imports\/[^/]+/);
  await expect(page.getByText('Tamamlandı', { exact: true }).first()).toBeVisible();
  return page.getByRole('heading', { level: 1 }).innerText();
}

async function reconcile(page, providers) {
  await page.goto('/runs/new');
  const posSelect = page.getByLabel('Kasa dosyası');
  await expect(posSelect.locator('option', { hasText: pos })).toHaveCount(1);
  await posSelect.selectOption({ label: await posSelect.locator('option', { hasText: pos }).innerText() });
  for (const provider of providers) {
    await page.getByRole('checkbox', { name: new RegExp(provider) }).check();
  }
  await page.getByRole('button', { name: 'Mutabakatı çalıştır' }).click();
  await page.getByRole('link', { name: 'Bu çalıştırmanın farkları' }).click();
  await page.getByRole('link', { name: 'ODEME-4821 ayrıntısı' }).click();
  await expect(page.getByRole('heading', { name: 'ODEME-4821' })).toBeVisible();
}

test('750 TRY is traced from missing settlement to reviewed source evidence', async ({ page, browser }) => {
  await login(page, 'operator');
  await upload(page, pos, 'POS', '2026-12-01');
  const firstFilename = await upload(page, first, 'PROVIDER', '2026-12-02');
  await reconcile(page, [firstFilename]);
  await expect(page.getByText('İlgili kaynak satırı bulunamadı.')).toBeVisible();
  await expect(page.getByText(/750,00/).first()).toBeVisible();

  const laterFilename = await upload(page, later, 'PROVIDER', '2026-12-03');
  await reconcile(page, [firstFilename, laterFilename]);
  await expect(page.getByText('Sonraki ödeme raporunda kanıt bulundu.', { exact: false }).first()).toBeVisible();
  await expect(page.getByText(laterFilename, { exact: true })).toBeVisible();
  const casePath = new URL(page.url()).pathname;

  const reviewer = await browser.newContext();
  try {
    const reviewPage = await reviewer.newPage();
    await login(reviewPage, 'reviewer');
    await reviewPage.goto(casePath);
    await reviewPage.getByLabel('Karar gerekçesi').fill('Sonraki ödeme raporunda aynı referans doğrulandı.');
    await reviewPage.getByRole('button', { name: 'Vakayı kapat' }).click();
    await expect(reviewPage.getByText('İnceleme kapatıldı.')).toBeVisible();
  } finally {
    await reviewer.close();
  }
});

test('invalid CSV shows why it cannot be reconciled and reopens the same import', async ({ page }) => {
  await login(page, 'operator');
  async function submitInvalid() {
    await page.goto('/imports');
    await page.getByLabel('Rapor tarihi', { exact: true }).fill('2026-12-05');
    await page.getByLabel('CSV dosyası', { exact: true }).setInputFiles(
      fileURLToPath(new URL('../../samples/edge/invalid-pos.csv', import.meta.url)),
    );
    await page.getByRole('button', { name: 'Dosyayı yükle' }).click();
    await page.waitForURL(/\/imports\/[^/]+/);
  }

  await submitInvalid();
  await expect(page.getByText('Kontrol tamamlandı', { exact: true })).toBeVisible();
  await expect(page.getByText('Mutabakata uygun değil', { exact: true })).toBeVisible();
  await expect(page.getByText('Karantinaya alınan geçerli satır', { exact: true })).toBeVisible();
  await expect(page.getByText('INVALID_AMOUNT', { exact: true })).toBeVisible();
  await expect(page.getByText('MISSING_ORIGINAL_REFERENCE', { exact: true })).toBeVisible();
  await expect(page.getByRole('link', { name: 'Yeni mutabakat', exact: true })).toBeHidden();
  const importPath = new URL(page.url()).pathname;

  await submitInvalid();
  await expect(page.getByText('Bu dosya zaten yüklenmişti. Önceki sonuç açıldı.')).toBeVisible();
  expect(new URL(page.url()).pathname).toBe(importPath);
  await page.goto('/imports');
  await expect(page.getByText('invalid-pos.csv', { exact: true })).toHaveCount(1);
});
