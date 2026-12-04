export type Id = string | number;
export type Source = 'POS' | 'PROVIDER';
export type JobStatus = 'QUEUED' | 'RUNNING' | 'COMPLETED' | 'FAILED' | 'RECOVERY_REQUIRED';
export type CaseStatus = 'OPEN' | 'EVIDENCE_FOUND' | 'CLOSED';

export interface Session {
  username: string;
  roles: string[];
}

export interface ImportRecord {
  id: Id;
  source: Source;
  reportDate: string;
  filename: string;
  origin: 'CSV' | 'SOAP';
  status: JobStatus;
  totalRows: number;
  acceptedRows: number;
  rejectedRows: number;
  duplicateRows: number;
  createdAt: string;
  error?: string | null;
}

export interface ImportError {
  lineNumber: number;
  code: string;
  message: string;
}

export interface RunRecord {
  id: Id;
  businessDate: string;
  status: JobStatus;
  posImportId: Id;
  providerImportIds: Id[];
  createdAt: string;
  expectedMinor: string | null;
  reportedMinor: string | null;
  differenceMinor: string | null;
  matchedCount: number;
  caseCount: number;
  error?: string | null;
}

export interface Evidence {
  source: Source;
  filename: string;
  lineNumber: number;
  reference: string | null;
  amountMinor: string | null;
  payoutId?: string | null;
}

export interface CaseHistory {
  status: CaseStatus;
  actor: string;
  reason: string;
  createdAt: string;
}

export interface ReviewCase {
  id: Id;
  runId: Id;
  branch: string | null;
  reference: string | null;
  reason: string;
  status: CaseStatus;
  version: number;
  expectedMinor: string | null;
  reportedMinor: string | null;
  differenceMinor: string | null;
  sourceEvidence?: Evidence[];
  history?: CaseHistory[];
}

export const jobStatuses: Record<JobStatus, string> = {
  QUEUED: 'Sırada',
  RUNNING: 'İşleniyor',
  COMPLETED: 'Tamamlandı',
  FAILED: 'Başarısız',
  RECOVERY_REQUIRED: 'Kurtarma bekliyor',
};

export const caseStatuses: Record<CaseStatus, string> = {
  OPEN: 'Açık',
  EVIDENCE_FOUND: 'Kanıt bulundu',
  CLOSED: 'Kapalı',
};

const reasonLabels: Record<string, string> = {
  MISSING_FROM_PAYOUT: 'İlk ödeme raporunda bulunamadı',
  LATE_PAYOUT: 'Sonraki ödeme raporunda bulundu',
  AMOUNT_MISMATCH: 'Tutar farkı',
  AMBIGUOUS_REFERENCE: 'Belirsiz referans',
  UNEXPECTED_PROVIDER_MOVEMENT: 'Sağlayıcıda fazladan hareket',
  PAYOUT_TOTAL_MISMATCH: 'Hakediş toplamı farklı',
};

export const sourceLabel = (source: Source) => source === 'POS' ? 'Kasa kaydı' : 'Sağlayıcı raporu';
export const jobActive = (status: JobStatus) => status === 'QUEUED' || status === 'RUNNING';
export const reasonLabel = (code: string) => reasonLabels[code] ?? code;
export const sameId = (first: Id, second: Id) => String(first) === String(second);

const wholeAmount = new Intl.NumberFormat('tr-TR');
const dateFormat = new Intl.DateTimeFormat('tr-TR', { dateStyle: 'medium', timeZone: 'Europe/Istanbul' });
const datetimeFormat = new Intl.DateTimeFormat('tr-TR', {
  dateStyle: 'medium',
  timeStyle: 'short',
  timeZone: 'Europe/Istanbul',
});

export function formatMoney(minor: string | null | undefined): string {
  if (minor == null || !/^-?\d+$/.test(minor)) return '—';
  const total = BigInt(minor);
  const magnitude = total < 0n ? -total : total;
  const sign = total < 0n ? '−' : '';
  const remainder = (magnitude % 100n).toString().padStart(2, '0');
  return `${sign}₺${wholeAmount.format(magnitude / 100n)},${remainder}`;
}

export function formatDate(value: string | null | undefined, includeTime = false): string {
  if (!value) return '—';
  const date = new Date(value.length === 10 ? `${value}T12:00:00+03:00` : value);
  if (Number.isNaN(date.getTime())) return '—';
  return (includeTime ? datetimeFormat : dateFormat).format(date);
}

export function newestFirst<T extends { createdAt: string }>(records: T[]): T[] {
  return [...records].sort((left, right) => Date.parse(right.createdAt) - Date.parse(left.createdAt));
}

export function canReconcileImport(item: ImportRecord): boolean {
  return item.status === 'COMPLETED' && item.totalRows > 0 && item.rejectedRows === 0;
}

export function datePlusDays(date: string, days: number): string {
  const utc = new Date(`${date}T12:00:00Z`);
  if (Number.isNaN(utc.getTime())) return '';
  utc.setUTCDate(utc.getUTCDate() + days);
  return utc.toISOString().slice(0, 10);
}

export type BankOutcome = 'WAITING' | 'VERIFIED' | 'VERIFIED_LATE' | 'MISSING' | 'MISMATCH' | 'AMBIGUOUS' | 'UNRESOLVED_REFERENCE';

export interface BankStatement {
  id: string;
  statementDate: string;
  accountCode: string;
  filename: string;
  origin: 'CSV' | 'REST' | 'CAMT053';
  status: JobStatus;
  entryCount: number | null;
  validationError: string | null;
  error: string | null;
}

export interface BankRun {
  id: string;
  providerImportId: string;
  payoutReference: string;
  payoutDate: string;
  providerLine: number;
  providerFilename: string;
  reportedMinor: string;
  bankMinor: string | null;
  differenceMinor: string | null;
  outcome: BankOutcome | null;
  status: JobStatus;
  error: string | null;
}

export interface BankEvidence {
  filename: string;
  origin: BankStatement['origin'];
  lineNumber: number;
  entryId: string;
  payoutReference: string | null;
  bookedDate: string;
  amountMinor: string;
}

export interface BankRunDetail {
  run: BankRun;
  evidence: BankEvidence[];
  statements: Pick<BankStatement, 'id' | 'statementDate' | 'filename' | 'origin'>[];
}

export interface BankCase {
  id: string;
  payoutReference: string;
  runId: string;
  status: CaseStatus;
  version: number;
  outcome: BankOutcome;
}

export interface BankCaseDetail {
  item: BankCase;
  run: BankRun;
  evidence: BankEvidence[];
  history: (CaseHistory & { runId: string })[];
}
