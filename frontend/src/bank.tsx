import { useState } from 'react';
import type { FormEvent } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import { api } from './api';
import { canReconcileImport, datePlusDays, formatDate, formatMoney, jobActive } from './model';
import type { BankEvidence, BankOutcome, BankRun, BankStatement } from './model';
import { LoadError, RetryJob, Table } from './pages';
import { CaseBadge, Empty, JobBadge, Link, Notice, PageHeading, Panel, Waiting, messageOf, navigate, useDataQuery } from './ui';

const outcomes: Record<BankOutcome, string> = {
  WAITING: 'Ekstre bekleniyor',
  VERIFIED: 'Bankada doğrulandı',
  VERIFIED_LATE: 'Gecikmeli doğrulandı',
  MISSING: 'Bankada bulunamadı',
  MISMATCH: 'Banka tutarı farklı',
  AMBIGUOUS: 'Birden fazla banka kaydı',
  UNRESOLVED_REFERENCE: 'Banka referansı incelenmeli',
};

const outcomeLabel = (outcome: BankOutcome | null) => outcome ? outcomes[outcome] : '—';
const origins: Record<BankStatement['origin'], string> = { CSV: 'CSV', CAMT053: 'ISO 20022 camt.053', REST: '.NET REST' };
const originLabel = (statement: { origin: BankStatement['origin'] }) => origins[statement.origin];
const selectable = (statement: BankStatement) => statement.status === 'COMPLETED' && statement.entryCount !== null;

export function BankPage({ canWrite, search }: { canWrite: boolean; search: string }) {
  const statements = useDataQuery(['bank', 'imports'], api.bankImports, { hasActiveWork: (items) => items.some((item) => jobActive(item.status)) });
  const runs = useDataQuery(['bank', 'runs'], api.bankRuns, { hasActiveWork: (items) => items.some((item) => jobActive(item.status)) });
  const cases = useDataQuery(['bank', 'cases'], api.bankCases);
  return <>
    <PageHeading eyebrow="Hakediş kontrolü" title="Banka doğrulaması" description="Sağlayıcının bildirdiği hakedişi banka ekstresindeki gerçek alacak kaydıyla karşılaştırın." />
    {canWrite && <BankSources />}
    {canWrite && <NewBankRun search={search} statements={statements.data ?? []} />}
    <Panel title="Banka ekstreleri">
      {statements.error ? <LoadError error={statements.error} refresh={statements.refresh} /> : !statements.data ? <Waiting /> :
        !statements.data.length ? <Empty title="Henüz ekstre yok" /> :
          <Table headers={['Dosya', 'Ekstre tarihi', 'Kaynak', 'Hareket', 'Durum']}>{statements.data.map((item) => <tr key={item.id}>
            <td><Link className="plain-link" to={`/bank/imports/${item.id}`}>{item.filename}</Link></td>
            <td>{formatDate(item.statementDate)}</td><td>{originLabel(item)}</td><td>{item.entryCount ?? '—'}</td><td><StatementStatus item={item} /></td>
          </tr>)}</Table>}
    </Panel>
    <Panel title="Banka kontrolleri">
      {runs.error ? <LoadError error={runs.error} refresh={runs.refresh} /> : !runs.data ? <Waiting /> :
        !runs.data.length ? <Empty title="Henüz banka kontrolü yok" /> :
          <Table headers={['Hakediş', 'Rapor tarihi', 'Bildirilen', 'Banka', 'Sonuç']}>{runs.data.map((item) => <tr key={item.id}>
            <td><Link className="plain-link" to={`/bank/runs/${item.id}`}>{item.payoutReference}</Link></td>
            <td>{formatDate(item.payoutDate)}</td><td>{formatMoney(item.reportedMinor)}</td><td>{formatMoney(item.bankMinor)}</td>
            <td>{item.outcome ? outcomeLabel(item.outcome) : <JobBadge status={item.status} />}</td>
          </tr>)}</Table>}
    </Panel>
    <Panel title="Banka inceleme kuyruğu">
      {cases.error ? <LoadError error={cases.error} refresh={cases.refresh} /> : !cases.data ? <Waiting /> :
        !cases.data.length ? <Empty title="Henüz banka vakası yok" /> :
          <Table headers={['Hakediş', 'Son bulgu', 'Durum']}>{cases.data.map((item) => <tr key={item.id}>
            <td><Link className="plain-link" to={`/bank/cases/${item.id}`}>{item.payoutReference}</Link></td>
            <td>{outcomeLabel(item.outcome)}</td><td><CaseBadge status={item.status} /></td>
          </tr>)}</Table>}
    </Panel>
  </>;
}

function BankSources() {
  const cache = useQueryClient();
  const integrations = useDataQuery(['integrations'], api.integrations);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [source, setSource] = useState<BankStatement['origin']>('CSV');

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const data = new FormData(event.currentTarget);
    const date = String(data.get('statementDate'));
    setError('');
    setBusy(true);
    try {
      const file = data.get('statementFile');
      if (source !== 'REST' && (!(file instanceof File) || !file.size)) throw new Error('Bir ekstre dosyası seçin.');
      const { item, reused } = source === 'REST' ? await api.pullBank(date) : await api.uploadBank(file as File, date, source);
      cache.setQueryData(['bank', 'import', item.id], item);
      void cache.invalidateQueries({ queryKey: ['bank', 'imports'] });
      navigate(`/bank/imports/${item.id}${reused ? '?reused=1' : ''}`);
    } catch (failure) { setError(messageOf(failure)); }
    finally { setBusy(false); }
  }

  return <Panel title="Ekstre ekle" subtitle="Demo banka hesabı DEMO-TRY-01">
    <form className="panel-body upload-form" onSubmit={submit}>
      <div className="form-grid">
        <div><label htmlFor="bank-source">Ekstre kaynağı</label><select id="bank-source" value={source} onChange={(event) => setSource(event.target.value as BankStatement['origin'])}>
          <option value="CSV">CSV dosyası</option><option value="CAMT053">ISO 20022 camt.053 XML</option>{integrations.data?.bankRest && <option value="REST">.NET banka servisi</option>}
        </select></div>
        <div><label htmlFor="statementDate">Ekstre tarihi</label><input id="statementDate" name="statementDate" type="date" required /></div>
      </div>
      {source !== 'REST' && <div>
        <label htmlFor="statementFile">{source === 'CAMT053' ? 'Banka XML dosyası' : 'Banka CSV dosyası'}</label>
        <input key={source} id="statementFile" name="statementFile" type="file"
          accept={source === 'CAMT053' ? '.xml,application/xml,text/xml' : '.csv,text/csv'} required />
      </div>}
      {error && <Notice>{error}</Notice>}
      <button className="button primary" disabled={busy}>{busy ? 'Ekstre alınıyor…' : source === 'REST' ? 'Bankadan ekstre al' : 'Ekstreyi yükle'}</button>
    </form>
  </Panel>;
}

function NewBankRun({ search, statements }: { search: string; statements: BankStatement[] }) {
  const cache = useQueryClient();
  const providers = useDataQuery(['imports', 'list'], api.imports, { hasActiveWork: (items) => items.some((item) => jobActive(item.status)) });
  const initialId = new URLSearchParams(search).get('provider') ?? '';
  const directProvider = useDataQuery(['imports', 'detail', initialId], (signal) => api.import(initialId, signal), { enabled: Boolean(initialId) });
  const [providerId, setProviderId] = useState(initialId);
  const [statementIds, setStatementIds] = useState<string[]>([]);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');

  const imports = providers.data ?? [];
  const direct = directProvider.data;
  const candidates = direct && !imports.some((item) => String(item.id) === String(direct.id)) ? [direct, ...imports] : imports;
  const eligible = candidates.filter((item) => item.source === 'PROVIDER' && canReconcileImport(item));
  const date = eligible.find((item) => String(item.id) === providerId)?.reportDate;
  const shown = statements.filter((item) => date && selectable(item) && item.statementDate >= date && item.statementDate <= datePlusDays(date, 14));

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    setBusy(true);
    setError('');
    try {
      const run = await api.createBankRun(providerId, statementIds);
      void cache.invalidateQueries({ queryKey: ['bank', 'runs'] });
      navigate(`/bank/runs/${run.id}`);
    } catch (failure) { setError(messageOf(failure)); }
    finally { setBusy(false); }
  }

  return <Panel title="Yeni banka kontrolü" subtitle="Hakediş gününden başlayarak gün başına bir ekstre seçin. İlk iki günün ekstresi gelmeden eksik ödeme kararı verilmez.">
    <form className="panel-body upload-form" onSubmit={submit}>
      <div><label htmlFor="bank-provider">Sağlayıcı raporu</label><select id="bank-provider" value={providerId} onChange={(event) => { setProviderId(event.target.value); setStatementIds([]); }} required>
        <option value="">Rapor seçin</option>{eligible.map((item) => <option value={item.id} key={item.id}>{formatDate(item.reportDate)} · {item.filename}</option>)}
      </select></div>
      {providers.error && <LoadError error={providers.error} refresh={providers.refresh} />}
      {date && <fieldset className="check-list">
        <legend>Banka ekstreleri</legend>
        {shown.length === 0 && <p>Bu rapor için seçilebilir ekstre yok. Kontrolü beklemede olarak kaydedebilirsiniz.</p>}
        {shown.map((item) => <label key={item.id} className="checkbox-row">
          <input type="checkbox" checked={statementIds.includes(item.id)}
            disabled={!statementIds.includes(item.id) && shown.some((other) => other.statementDate === item.statementDate && statementIds.includes(other.id))}
            onChange={(event) => setStatementIds(event.target.checked ? [...statementIds, item.id] : statementIds.filter((id) => id !== item.id))} />
          {formatDate(item.statementDate)} · {item.filename} ({originLabel(item)}, {item.entryCount} hareket)
        </label>)}
      </fieldset>}
      {error && <Notice>{error}</Notice>}
      <button className="button primary" disabled={busy || !date}>{busy ? 'Kontrol sıraya alınıyor…' : 'Banka kontrolünü başlat'}</button>
    </form>
  </Panel>;
}

function StatementStatus({ item }: { item: BankStatement }) {
  return item.validationError ? <span className="badge badge-failed">Kontrole uygun değil</span> : <JobBadge status={item.status} />;
}

export function BankImportPage({ id, reviewer, reused }: { id: string; reviewer: boolean; reused: boolean }) {
  const cache = useQueryClient();
  const query = useDataQuery(['bank', 'import', id], (signal) => api.bankImport(id, signal), { hasActiveWork: (item) => jobActive(item.status) });
  const item = query.data;
  return <>
    <Link to="/bank" className="plain-link back-link">← Banka doğrulaması</Link>
    <PageHeading eyebrow="Banka ekstresi" title={item?.filename ?? 'Ekstre ayrıntısı'} description={item ? `${formatDate(item.statementDate)} · ${item.accountCode} · ${originLabel(item)}` : 'Ekstre doğrulama durumu'} />
    {reused && <Notice positive>Bu dosya zaten yüklenmişti. Önceki sonuç açıldı.</Notice>}
    {query.error ? <LoadError error={query.error} refresh={query.refresh} /> : !item ? <Waiting /> :
      <Panel title="Ekstre kontrolü" actions={<StatementStatus item={item} />}>
        <div className="panel-body">
          <dl className="metrics"><div><dt>Hareket sayısı</dt><dd>{item.entryCount ?? '—'}</dd></div></dl>
          {item.validationError && <Notice>{item.validationError}</Notice>}
          {item.error && <Notice>{item.error}</Notice>}
          {reviewer && <RetryJob status={item.status} refresh={query.refresh} retry={async () => {
            await api.retryBankImport(id);
            void cache.invalidateQueries({ queryKey: ['bank', 'imports'] });
          }} />}
        </div>
      </Panel>}
  </>;
}

function BankAmounts({ run }: { run: BankRun }) {
  return <dl className="metrics">
    <div><dt>Sağlayıcı tutarı</dt><dd>{formatMoney(run.reportedMinor)}</dd></div>
    <div><dt>Banka tutarı</dt><dd>{formatMoney(run.bankMinor)}</dd></div>
    <div><dt>Fark</dt><dd>{formatMoney(run.differenceMinor)}</dd></div>
    <div><dt>Beklenen son gün</dt><dd>{formatDate(datePlusDays(run.payoutDate, 1))}</dd></div>
  </dl>;
}

function BankEvidenceTable({ evidence, outcome }: { evidence: BankEvidence[]; outcome: BankOutcome | null }) {
  const unresolved = outcome === 'UNRESOLVED_REFERENCE';
  return <Panel title={unresolved ? 'İncelenecek referanssız banka hareketleri' : 'Eşleşen banka hareketleri'}
    subtitle={unresolved ? 'Tutar benzerliği inceleme için gösteriliyor. Hakedişle bağlantı henüz doğrulanmadı.' : undefined}>
    {evidence.length ? <Table headers={['Hareket', 'Kayıt tarihi', 'Tutar', 'Kaynak satırı']}>{evidence.map((entry) => <tr key={entry.entryId}>
      <td>{entry.entryId}</td><td>{formatDate(entry.bookedDate)}</td><td>{formatMoney(entry.amountMinor)}</td><td>{entry.filename} · {entry.origin === 'CAMT053' ? `XML hareketi ${entry.lineNumber}` : `Satır ${entry.lineNumber}`}</td>
    </tr>)}</Table> : <Empty title="Bu kontrolde eşleşen banka hareketi yok" />}
  </Panel>;
}

export function BankRunPage({ id, reviewer }: { id: string; reviewer: boolean }) {
  const query = useDataQuery(['bank', 'run', id], (signal) => api.bankRun(id, signal), { hasActiveWork: ({ run }) => jobActive(run.status) });
  const result = query.data;
  const run = result?.run;
  return <>
    <Link to="/bank" className="plain-link back-link">← Banka doğrulaması</Link>
    <PageHeading eyebrow="Banka kontrolü" title={run?.payoutReference ?? 'Banka kontrolü ayrıntısı'}
      description={run ? `${run.providerFilename} · Satır ${run.providerLine}` : 'Kontrol sonucu ve kaynak ekstreler'} />
    {query.error ? <LoadError error={query.error} refresh={query.refresh} /> : !run || !result ? <Waiting /> : <>
      <Panel title={run.outcome ? outcomeLabel(run.outcome) : 'Kontrol durumu'} actions={<JobBadge status={run.status} />}>
        <div className="panel-body"><BankAmounts run={run} />
          {run.error && <Notice>{run.error}</Notice>}
          {reviewer && <RetryJob status={run.status} refresh={query.refresh} retry={() => api.retryBankRun(id)} />}
        </div>
      </Panel>
      <Panel title="Kontrole dahil ekstreler">
        {!result.statements.length ? <Empty title="Ekstre seçilmedi" /> : <Table headers={['Tarih', 'Dosya', 'Kaynak']}>
          {result.statements.map((item) => <tr key={item.id}><td>{formatDate(item.statementDate)}</td><td><Link className="plain-link" to={`/bank/imports/${item.id}`}>{item.filename}</Link></td><td>{originLabel(item)}</td></tr>)}
        </Table>}
      </Panel>
      {run.status === 'COMPLETED' && <BankEvidenceTable evidence={result.evidence} outcome={run.outcome} />}
    </>}
  </>;
}

export function BankCasePage({ id, reviewer }: { id: string; reviewer: boolean }) {
  const cache = useQueryClient();
  const query = useDataQuery(['bank', 'case', id], (signal) => api.bankCase(id, signal));
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const detail = query.data;

  async function close(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!detail) return;
    const reason = String(new FormData(event.currentTarget).get('reason'));
    setError('');
    setBusy(true);
    try {
      cache.setQueryData(['bank', 'case', id], await api.closeBankCase(id, detail.item.version, reason));
      void cache.invalidateQueries({ queryKey: ['bank', 'cases'] });
    } catch (failure) { setError(messageOf(failure)); query.refresh(); }
    finally { setBusy(false); }
  }

  return <>
    <Link to="/bank" className="plain-link back-link">← Banka doğrulaması</Link>
    <PageHeading eyebrow="Banka incelemesi" title={detail?.item.payoutReference ?? 'Banka vakası'} description="Son bulguyu ve inceleme kararlarını görüntüleyin." />
    {query.error ? <LoadError error={query.error} refresh={query.refresh} /> : !detail ? <Waiting /> : <>
      <Panel title={outcomeLabel(detail.item.outcome)} actions={<CaseBadge status={detail.item.status} />}>
        <div className="panel-body"><BankAmounts run={detail.run} /><Link className="plain-link" to={`/bank/runs/${detail.run.id}`}>Kaynak banka kontrolü</Link></div>
      </Panel>
      <BankEvidenceTable evidence={detail.evidence} outcome={detail.run.outcome} />
      <Panel title="Karar geçmişi"><Table headers={['Tarih', 'İşlemi yapan', 'Durum', 'Gerekçe']}>{detail.history.map((item, index) => <tr key={`${item.createdAt}-${index}`}>
        <td>{formatDate(item.createdAt, true)}</td><td>{item.actor}</td><td><CaseBadge status={item.status} /></td>
        <td>{item.reason} · <Link className="plain-link" to={`/bank/runs/${item.runId}`}>Kontrol</Link></td>
      </tr>)}</Table></Panel>
      {reviewer && detail.item.status !== 'CLOSED' && <Panel title="İnceleme kararı">
        <form className="panel-body upload-form" onSubmit={close}><div>
          <label htmlFor="bank-reason">Kapatma gerekçesi</label>
          <textarea id="bank-reason" name="reason" required maxLength={1000} rows={3} />
        </div>{error && <Notice>{error}</Notice>}
          <button className="button primary" disabled={busy}>{busy ? 'Karar kaydediliyor…' : 'Vakayı kapat'}</button>
        </form>
      </Panel>}
    </>}
  </>;
}
