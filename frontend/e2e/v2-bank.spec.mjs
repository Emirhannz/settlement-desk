import { expect, test } from '@playwright/test';
import { fileURLToPath } from 'node:url';

const bankFixture = (name) => fileURLToPath(new URL('../../samples/bank/' + name, import.meta.url));

async function login(page, username) {
  await page.goto('/');
  await page.getByLabel('Kullanıcı adı').fill(username);
  const variable = username === 'operator' ? 'APP_OPERATOR_PASSWORD' : 'APP_REVIEWER_PASSWORD';
  await page.getByLabel('Parola').fill(process.env[variable] || 'settlement-local-' + username);
  await page.getByRole('button', { name: 'Oturum aç' }).click();
  await expect(page.getByRole('heading', { name: 'Oturum aç' })).toBeHidden();
}

async function addStatement(page, date, file) {
  await page.goto('/bank');
  await page.getByLabel('Ekstre tarihi').fill(date);
  if (file) {
    await page.getByLabel('Banka CSV dosyası').setInputFiles(bankFixture(file));
  } else {
    await page.getByLabel('Ekstre kaynağı').selectOption('REST');
  }
  await page.getByRole('button', { name: file ? 'Ekstreyi yükle' : 'Bankadan ekstre al' }).click();
  await page.waitForURL(/\/bank\/imports\//);
  await expect(page.getByText('Tamamlandı', { exact: true })).toBeVisible();
  return page.url();
}

async function check(page, providerId, names, result) {
  await page.goto('/bank?provider=' + providerId);
  for (const name of names) {
    await page.getByRole('checkbox', { name: new RegExp(name) }).check();
  }
  await page.getByRole('button', { name: 'Banka kontrolünü başlat' }).click();
  await expect(page.getByRole('heading', { name: result })).toBeVisible();
}

test('SOAP report and .NET statement close an independent bank case', async ({ page, browser }) => {
  test.skip(process.env.SETTLEMENT_E2E_INTEGRATIONS !== '1', 'Needs local SOAP and .NET demo services.');
  await login(page, 'operator');
  await page.goto('/imports');
  await page.getByLabel('SOAP tarihi').fill('2026-12-02');
  await page.getByRole('button', { name: 'SOAP raporunu al' }).click();
  await page.waitForURL(/\/imports\/[^/]+/);
  await expect(page.getByText('Tamamlandı', { exact: true })).toBeVisible();
  const providerId = new URL(page.url()).pathname.split('/').at(-1);

  await page.goto('/imports');
  await page.getByLabel('SOAP tarihi').fill('2026-12-02');
  await page.getByRole('button', { name: 'SOAP raporunu al' }).click();
  await expect(page.getByText('Bu dosya zaten yüklenmişti. Önceki sonuç açıldı.')).toBeVisible();

  await addStatement(page, '2026-12-02');
  await check(page, providerId, ['bank-rest-2026-12-02.csv'], 'Ekstre bekleniyor');

  await addStatement(page, '2026-12-03', 'bank-2026-12-03-mismatch.csv');
  await check(page, providerId, ['bank-rest-2026-12-02.csv', 'bank-2026-12-03-mismatch.csv'], 'Banka tutarı farklı');
  await expect(page.getByText(/250,00/).first()).toBeVisible();

  await addStatement(page, '2026-12-03');
  await check(page, providerId, ['bank-rest-2026-12-02.csv', 'bank-rest-2026-12-03.csv'], 'Bankada doğrulandı');
  await expect(page.getByText('BANK-1203-01')).toBeVisible();
  await page.goto('/bank');
  const queue = page.locator('section').filter({ has: page.getByRole('heading', { name: 'Banka inceleme kuyruğu' }) });
  await queue.getByRole('link', { name: 'HAKEDIS-20261202' }).click();
  await expect(page.getByText('Kanıt bulundu', { exact: true }).first()).toBeVisible();
  const caseUrl = page.url();

  const context = await browser.newContext();
  try {
    const reviewer = await context.newPage();
    await login(reviewer, 'reviewer');
    await reviewer.goto(caseUrl);
    await reviewer.getByLabel('Kapatma gerekçesi').fill('Ekstrede aynı hakediş referansı ve tutar doğrulandı.');
    await reviewer.getByRole('button', { name: 'Vakayı kapat' }).click();
    await expect(reviewer.getByText('Kapalı', { exact: true }).first()).toBeVisible();
  } finally {
    await context.close();
  }
});

test('camt.053 keeps an unreferenced credit under review and verifies the exact reference', async ({ page }) => {
  test.skip(process.env.SETTLEMENT_E2E_INTEGRATIONS !== '1', 'Needs the SOAP demo provider.');
  await login(page, 'operator');
  await page.goto('/imports');
  await page.getByLabel('SOAP tarihi').fill('2026-12-02');
  await page.getByRole('button', { name: 'SOAP raporunu al' }).click();
  await page.waitForURL(/\/imports\/[^/]+/);
  await expect(page.getByText('Tamamlandı', { exact: true })).toBeVisible();
  const providerId = new URL(page.url()).pathname.split('/').at(-1);

  async function uploadXml(day, suffix = '') {
    await page.goto('/bank');
    await page.getByLabel('Ekstre kaynağı').selectOption('CAMT053');
    await page.getByLabel('Ekstre tarihi').fill(day);
    const name = `bank-${day}${suffix}.xml`;
    await page.getByLabel('Banka XML dosyası').setInputFiles(
      fileURLToPath(new URL('../../samples/camt053/' + name, import.meta.url)),
    );
    await page.getByRole('button', { name: 'Ekstreyi yükle' }).click();
    await page.waitForURL(/\/bank\/imports\//);
    await expect(page.getByText('Tamamlandı', { exact: true })).toBeVisible();
    return name;
  }

  const first = await uploadXml('2026-12-02');
  const unreferenced = await uploadXml('2026-12-03', '-unreferenced');
  await check(page, providerId, [first, unreferenced], 'Banka referansı incelenmeli');
  await expect(page.getByText('BANK-1203-UNREF', { exact: true })).toBeVisible();
  await expect(page.getByRole('heading', { name: 'İncelenecek referanssız banka hareketleri' })).toBeVisible();

  const confirmed = await uploadXml('2026-12-03');
  await check(page, providerId, [first, confirmed], 'Bankada doğrulandı');
  await expect(page.getByText('BANK-1203-01', { exact: true })).toBeVisible();
  await expect(page.getByText(/XML hareketi 1/)).toBeVisible();
});
