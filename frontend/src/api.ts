import type { BankCase, BankCaseDetail, BankRun, BankRunDetail, BankStatement, Id, ImportError, ImportRecord, ReviewCase, RunRecord, Session, Source } from './model';

const base = '/api/v1';

export class ApiError extends Error {
  readonly status: number;

  constructor(status: number, message: string) {
    super(message);
    this.status = status;
  }
}

const statusMessages: Record<number, string> = {
  400: 'Gönderilen bilgileri kontrol edin.',
  401: 'Oturum açmanız veya bilgilerinizi kontrol etmeniz gerekiyor.',
  403: 'Bu işlemi yapma yetkiniz yok.',
  404: 'Bu kayıt bulunamadı.',
  409: 'Kayıt değişti veya işlem zaten bekliyor. Veriyi yenileyip tekrar deneyin.',
  413: 'Dosya yükleme sınırını aşıyor.',
};

async function request<T>(path: string, options?: RequestInit, readHeaders?: (headers: Headers) => void): Promise<T> {
  const response = await fetch(base + path, { credentials: 'same-origin', ...options });
  if (!response.ok) {
    if (response.status === 401 && !options?.signal?.aborted && !path.startsWith('/auth/')) {
      window.dispatchEvent(new Event('settlement:session-expired'));
    }
    let explanation: string | undefined;
    if (response.headers.get('content-type')?.includes('json')) {
      const problem = await response.json().catch(() => ({}));
      if (typeof problem.detail === 'string') explanation = problem.detail;
      else if (typeof problem.message === 'string') explanation = problem.message;
    }
    throw new ApiError(response.status, explanation ?? statusMessages[response.status] ?? 'Sunucu isteği tamamlayamadı.');
  }
  readHeaders?.(response.headers);
  if (response.status === 204 || response.headers.get('content-length') === '0') return undefined as T;
  return response.json() as Promise<T>;
}

async function write<T>(path: string, options: RequestInit, readHeaders?: (headers: Headers) => void): Promise<T> {
  const csrf = await request<{ headerName: string; token: string }>('/auth/csrf');
  const headers = new Headers(options.headers);
  headers.set(csrf.headerName, csrf.token);
  return request<T>(path, { ...options, headers }, readHeaders);
}

const address = (type: string, id: Id) => `/${type}/${encodeURIComponent(String(id))}`;

const jsonPost = (value: unknown): RequestInit => ({
  method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(value),
});

async function submitImport<T>(path: string, options: RequestInit) {
  let reused = false;
  const item = await write<T>(path, options, (headers) => { reused = headers.get('X-Import-Reused') === 'true'; });
  return { item, reused };
}

export const api = {
  session: () => request<Session>('/auth/session'),
  login: (username: string, password: string) => write<void>('/auth/login', {
    method: 'POST',
    body: new URLSearchParams({ username, password }),
  }),
  logout: () => write<void>('/auth/logout', { method: 'POST' }),
  imports: (signal?: AbortSignal) => request<ImportRecord[]>('/imports', { signal }),
  import: (id: Id, signal?: AbortSignal) => request<ImportRecord>(address('imports', id), { signal }),
  importErrors: (id: Id, signal?: AbortSignal) => request<ImportError[]>(address('imports', id) + '/errors', { signal }),
  upload: (file: File, source: Source, reportDate: string) => {
    const body = new FormData();
    body.set('file', file);
    body.set('source', source);
    body.set('reportDate', reportDate);
    return submitImport<ImportRecord>('/imports', { method: 'POST', body });
  },
  integrations: (signal?: AbortSignal) => request<{ soap: boolean; bankRest: boolean }>('/integrations', { signal }),
  pullProvider: (date: string) => submitImport<ImportRecord>('/integrations/provider-report', jsonPost({ date })),
  pullBank: (date: string) => submitImport<BankStatement>('/integrations/bank-statement', jsonPost({ date })),
  uploadBank: (file: File, statementDate: string, format: 'CSV' | 'CAMT053') => {
    const body = new FormData();
    body.set('file', file);
    body.set('statementDate', statementDate);
    body.set('format', format);
    return submitImport<BankStatement>('/bank-imports', { method: 'POST', body });
  },
  bankImports: (signal?: AbortSignal) => request<BankStatement[]>('/bank-imports?limit=100', { signal }),
  bankImport: (id: Id, signal?: AbortSignal) => request<BankStatement>(address('bank-imports', id), { signal }),
  retryBankImport: (id: Id) => write<BankStatement>(address('bank-imports', id) + '/retry', { method: 'POST' }),
  bankRuns: (signal?: AbortSignal) => request<BankRun[]>('/bank-runs', { signal }),
  bankRun: (id: Id, signal?: AbortSignal) => request<BankRunDetail>(address('bank-runs', id), { signal }),
  createBankRun: (providerImportId: string, statementIds: string[]) =>
    write<BankRun>('/bank-runs', jsonPost({ providerImportId, statementIds })),
  retryBankRun: (id: Id) => write<BankRun>(address('bank-runs', id) + '/retry', { method: 'POST' }),
  bankCases: (signal?: AbortSignal) => request<BankCase[]>('/bank-cases', { signal }),
  bankCase: (id: Id, signal?: AbortSignal) => request<BankCaseDetail>(address('bank-cases', id), { signal }),
  closeBankCase: (id: Id, version: number, reason: string) =>
    write<BankCaseDetail>(address('bank-cases', id) + '/decisions', {
      ...jsonPost({ reason }),
      headers: { 'Content-Type': 'application/json', 'If-Match': `"${version}"` },
    }),
  retryImport: (id: Id) => write<ImportRecord>(address('imports', id) + '/retry', { method: 'POST' }),
  runs: (signal?: AbortSignal) => request<RunRecord[]>('/runs', { signal }),
  run: (id: Id, signal?: AbortSignal) => request<RunRecord>(address('runs', id), { signal }),
  createRun: (businessDate: string, posImportId: Id, providerImportIds: Id[]) =>
    write<RunRecord>('/runs', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ businessDate, posImportId, providerImportIds }),
    }),
  retryRun: (id: Id) => write<RunRecord>(address('runs', id) + '/retry', { method: 'POST' }),
  casePage: async (filters: URLSearchParams, signal?: AbortSignal) => {
    let nextOffset: number | undefined;
    const items = await request<ReviewCase[]>(`/cases?${filters}`, { signal }, (headers) => {
      const value = headers.get('X-Next-Offset');
      if (value && /^[0-9]+$/.test(value)) nextOffset = Number(value);
    });
    return { items, nextOffset };
  },
  case: (id: Id, signal?: AbortSignal) => request<ReviewCase>(address('cases', id), { signal }),
  decide: (id: Id, version: number, reason: string) => write<ReviewCase>(address('cases', id) + '/decisions', {
    method: 'POST',
    headers: { 'Content-Type': 'application/json', 'If-Match': `"${version}"` },
    body: JSON.stringify({ decision: 'CLOSE', reason }),
  }),
};
