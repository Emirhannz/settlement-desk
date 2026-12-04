import assert from 'node:assert/strict';
import { test } from 'node:test';
import { canReconcileImport, datePlusDays, formatDate, formatMoney, jobActive, newestFirst, reasonLabel } from '../src/model.ts';
import type { ImportRecord } from '../src/model.ts';

test('money is formatted without floating-point rounding', () => {
  assert.equal(formatMoney('75000'), '₺750,00');
  assert.equal(formatMoney('-1'), '−₺0,01');
  assert.equal(formatMoney('9007199254740993123'), '₺90.071.992.547.409.931,23');
  assert.equal(formatMoney(null), '—');
  assert.equal(formatMoney('1.25'), '—');
});

test('calendar dates are interpreted in the market timezone', () => {
  assert.match(formatDate('2026-12-03'), /^3 /);
  assert.match(formatDate('2026-12-03T22:10:00Z', true), /^4 /);
  assert.equal(formatDate('geçersiz'), '—');
});

test('only active jobs should poll and queue order leaves source intact', () => {
  assert.equal(jobActive('QUEUED'), true);
  assert.equal(jobActive('RUNNING'), true);
  assert.equal(jobActive('RECOVERY_REQUIRED'), false);
  const older = { createdAt: '2026-12-02T00:00:00Z' };
  const newer = { createdAt: '2026-12-03T00:00:00Z' };
  const records = [older, newer];
  assert.deepEqual(newestFirst(records), [newer, older]);
  assert.deepEqual(records, [older, newer]);
  assert.equal(reasonLabel('LATE_PAYOUT'), 'Sonraki ödeme raporunda bulundu');
});

test('report selection requires a populated clean import and handles date boundaries', () => {
  const base: ImportRecord = {
    id: '1', source: 'POS', reportDate: '2026-12-31', filename: 'pos.csv', status: 'COMPLETED',
    totalRows: 3, acceptedRows: 3, rejectedRows: 0, duplicateRows: 0, createdAt: '2026-12-31T00:00:00Z',
  };
  assert.equal(canReconcileImport(base), true);
  assert.equal(canReconcileImport({ ...base, rejectedRows: 1 }), false);
  assert.equal(canReconcileImport({ ...base, totalRows: 0 }), false);
  assert.equal(canReconcileImport({ ...base, status: 'RUNNING' }), false);
  assert.equal(datePlusDays(base.reportDate, 1), '2027-01-01');
  assert.equal(datePlusDays(base.reportDate, 14), '2027-01-14');
});
