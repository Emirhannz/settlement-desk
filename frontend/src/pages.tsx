import { useEffect, useRef, useState } from 'react';
import { useQueryClient } from '@tanstack/react-query';
import type { FormEvent, ReactNode } from 'react';
import { ArrowDownLeft, ArrowLeft, ArrowRight, ChartNoAxesCombined, Check, CircleAlert, FileText, FileUp, Inbox, ListFilter, Plus, RefreshCw, Scale, UploadCloud } from 'lucide-react';
import { api, ApiError } from './api';
import { canReconcileImport, caseStatuses, datePlusDays, formatDate, formatMoney, jobActive, newestFirst, reasonLabel, sameId, sourceLabel } from './model';
import type { CaseStatus, Evidence, Id, ImportRecord, ReviewCase, RunRecord, Source } from './model';
import { CaseBadge, Empty, JobBadge, Link, Notice, PageHeading, Panel, Waiting, messageOf, navigate, useDataQuery } from './ui';

const keys = {
  imports: {
    list: ['imports', 'list'] as const,
    detail: (id: Id) => ['imports', 'detail', String(id)] as const,
    errors: (id: Id) => ['imports', 'errors', String(id)] as const,
  },
  runs: {
    list: ['runs', 'list'] as const,
    detail: (id: Id) => ['runs', 'detail', String(id)] as const,
  },
  cases: {
    all: ['cases'] as const,
    lists: ['cases', 'list'] as const,
    list: (filters: URLSearchParams) => ['cases', 'list', filters.toString()] as const,
    detail: (id: Id) => ['cases', 'detail', String(id)] as const,
  },
};

const importsActive = (items: ImportRecord[]) => items.some(({ status }) => jobActive(status));
const runsActive = (items: RunRecord[]) => items.some(({ status }) => jobActive(status));
const oneJobActive = (item: { status: ImportRecord['status'] }) => jobActive(item.status);

export function LoadError({ error, refresh }: { error: string; refresh: () => void }) {
  return <div className="load-error"><Notice>{error}</Notice><button className="button secondary small" onClick={refresh} type="button"><RefreshCw size={15} aria-hidden="true" /> Tekrar dene</button></div>;
}

function Actions({ canWrite }: { canWrite: boolean }) {
  if (!canWrite) return null;
  return <><Link className="button secondary" to="/imports"><FileUp size={16} aria-hidden="true" /> Dosya yükle</Link><Link className="button primary" to="/runs/new"><Plus size={17} aria-hidden="true" /> Yeni mutabakat</Link></>;
}

function StatCards({ run, reviewMetric }: { run?: RunRecord; reviewMetric?: { label: string; value: string } }) {
  const stats = [
    { label: 'Beklenen hakediş', value: formatMoney(run?.expectedMinor), icon: Scale, color: 'green' },
    { label: 'Bildirilen hakediş', value: formatMoney(run?.reportedMinor), icon: ArrowDownLeft, color: 'blue' },
    { label: 'Hakediş farkı', value: formatMoney(run?.differenceMinor), icon: ChartNoAxesCombined, color: 'sand' },
    { label: reviewMetric?.label ?? 'Açık incelemeler', value: reviewMetric?.value ?? '—', icon: CircleAlert, color: 'orange' },
  ];
  return <div className="stats-grid">{stats.map(({ label, value, icon: Icon, color }) => <div className="stat" key={label}>
    <div className="stat-label"><span className={`stat-icon ${color}`}><Icon size={16} aria-hidden="true" /></span>{label}</div>
    <strong>{value}</strong>
  </div>)}</div>;
}

export function Table({ headers, children }: { headers: string[]; children: ReactNode }) {
  return <div className="table-scroll"><table><thead><tr>{headers.map((header) => <th key={header} scope="col">{header}</th>)}</tr></thead><tbody>{children}</tbody></table></div>;
}

function RunsTable({ runs }: { runs: RunRecord[] }) {
  if (!runs.length) return <Empty title="Henüz mutabakat yok">İki kaynak dosyası yükleyerek ilk mutabakatı oluşturun.</Empty>;
  return <Table headers={['İş günü', 'Beklenen', 'Bildirilen', 'Fark', 'Durum', 'Ayrıntı']}>{runs.map((run) => <tr key={run.id}>
    <td className="cell-main">{formatDate(run.businessDate)}</td>
    <td className="money">{formatMoney(run.expectedMinor)}</td><td className="money">{formatMoney(run.reportedMinor)}</td>
    <td className="money">{formatMoney(run.differenceMinor)}</td>
    <td><JobBadge status={run.status} /></td>
    <td><Link to={`/runs/${run.id}`} className="row-arrow" label={`${formatDate(run.businessDate)} mutabakatı`}><ArrowRight size={17} aria-hidden="true" /></Link></td>
  </tr>)}</Table>;
}

export function HomePage({ canWrite }: { canWrite: boolean }) {
  const runs = useDataQuery(keys.runs.list, api.runs, { hasActiveWork: runsActive });
  const caseFilters = new URLSearchParams({ limit: '100' });
  const cases = useDataQuery(keys.cases.list(caseFilters), (signal) => api.casePage(caseFilters, signal));
  const ordered = runs.data ? newestFirst(runs.data) : [];
  const latest = ordered.find((run) => run.status === 'COMPLETED');
  const pending = cases.data?.items.filter((item) => item.status !== 'CLOSED');
  return <>
    <PageHeading eyebrow="Mutabakat" title="Genel bakış" description="Kasa tahsilatlarını sağlayıcı hakedişleriyle karşılaştırın ve açık farkları izleyin." actions={<Actions canWrite={canWrite} />} />
    {latest && <div className="stat-caption">Son tamamlanan iş günü <strong>{formatDate(latest.businessDate)}</strong></div>}
    <StatCards run={latest} reviewMetric={pending ? {
      label: cases.data?.nextOffset === undefined ? 'Açık incelemeler' : 'İlk 100 kayıttaki açık incelemeler',
      value: String(pending.length),
    } : undefined} />
    <div className="dashboard-columns">
      <Panel title="Son mutabakatlar" subtitle="İş günü bazında sonuç ve hakediş tutarları" actions={<Link className="plain-link" to="/history">Geçmiş <ArrowRight size={15} aria-hidden="true" /></Link>}>
        {runs.error ? <LoadError {...runs} error={runs.error} /> : !runs.data ? <Waiting /> : <RunsTable runs={ordered.slice(0, 5)} />}
      </Panel>
      <Panel title="İnceleme kuyruğu" subtitle="İnsan kararı bekleyen kayıtlar" actions={<Link className="plain-link" to="/cases"><ArrowRight size={17} aria-hidden="true" /> Tümü</Link>}>
        {cases.error ? <LoadError {...cases} error={cases.error} /> : !pending ? <Waiting /> : pending.length === 0 ? <Empty title="Açık fark yok" /> : <ul className="quick-cases">
          {pending.slice(0, 5).map((item) => <li key={item.id}><Link to={`/cases/${item.id}`}><div><strong>{item.reference || 'Toplu ödeme'}</strong><span>{reasonLabel(item.reason)}</span></div><div className="quick-value"><strong>{formatMoney(item.differenceMinor)}</strong><CaseBadge status={item.status} /></div></Link></li>)}
        </ul>}
      </Panel>
    </div>
  </>;
}

function ImportStatus({ record }: { record: ImportRecord }) {
  return record.status === 'COMPLETED' && record.rejectedRows > 0
    ? <span className="badge badge-failed">Mutabakata uygun değil</span>
    : <JobBadge status={record.status} />;
}

function ImportsTable({ imports }: { imports: ImportRecord[] }) {
  if (!imports.length) return <Empty title="Henüz yüklenen dosya yok">Bir kasa veya sağlayıcı CSV dosyasıyla başlayın.</Empty>;
  return <Table headers={['Dosya', 'Kaynak', 'Rapor tarihi', 'Satır', 'Durum', 'Ayrıntı']}>{imports.map((record) => <tr key={record.id}>
    <td className="cell-main file-cell"><FileText size={16} aria-hidden="true" /><span>{record.filename}</span></td>
    <td>{sourceLabel(record.source)} · {record.origin ?? 'CSV'}</td><td>{formatDate(record.reportDate)}</td><td>{record.totalRows ?? 0}</td>
    <td><ImportStatus record={record} /></td>
    <td><Link to={`/imports/${record.id}`} className="row-arrow" label={`${record.filename} ayrıntısı`}><ArrowRight size={17} aria-hidden="true" /></Link></td>
  </tr>)}</Table>;
}

export function ImportsPage({ canWrite }: { canWrite: boolean }) {
  const queryClient = useQueryClient();
  const imports = useDataQuery(keys.imports.list, api.imports, { hasActiveWork: importsActive });
  const integrations = useDataQuery(['integrations'], api.integrations, { enabled: canWrite });
  const [soapBusy, setSoapBusy] = useState(false);
  const [soapError, setSoapError] = useState('');
  const [source, setSource] = useState<Source>('POS');
  const [file, setFile] = useState<File>();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const fileInput = useRef<HTMLInputElement>(null);

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const data = new FormData(event.currentTarget);
    if (!file) return;
    setError('');
    setBusy(true);
    try {
      openImport(await api.upload(file, source, String(data.get('reportDate'))));
    } catch (failure) { setError(messageOf(failure)); }
    finally { setBusy(false); }
  }

  function openImport({ item, reused }: { item: ImportRecord; reused: boolean }) {
    queryClient.setQueryData(keys.imports.detail(item.id), item);
    void queryClient.invalidateQueries({ queryKey: keys.imports.list });
    navigate(`/imports/${item.id}${reused ? '?reused=1' : ''}`);
  }

  async function pullSoap(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const date = String(new FormData(event.currentTarget).get('soapDate'));
    setSoapError('');
    setSoapBusy(true);
    try { openImport(await api.pullProvider(date)); }
    catch (failure) { setSoapError(messageOf(failure)); }
    finally { setSoapBusy(false); }
  }

  return <>
    <PageHeading eyebrow="Veri kaynakları" title="Dosya yükleme" description="Kasa ve ödeme sağlayıcısı raporlarını ayrı ayrı içe aktarın." />
    {canWrite && <Panel title="CSV içe aktar" subtitle="Kaynağı ve dosyanın üzerindeki rapor tarihini seçin.">
      <form className="panel-body upload-form" onSubmit={submit}>
        <div className="form-grid">
          <div><label htmlFor="source">Kaynak</label><select id="source" aria-label="Kaynak" name="source" value={source} onChange={(event) => setSource(event.target.value as Source)}>
            <option value="POS">Kasa kaydı</option><option value="PROVIDER">Sağlayıcı raporu</option>
          </select></div>
          <div><label htmlFor="reportDate">Rapor tarihi</label><input id="reportDate" name="reportDate" type="date" required /></div>
        </div>
        <label htmlFor="file" className="file-area" onDragOver={(event) => event.preventDefault()} onDrop={(event) => {
          event.preventDefault();
          if (event.dataTransfer.files.length === 1 && fileInput.current) {
            fileInput.current.files = event.dataTransfer.files;
            setFile(event.dataTransfer.files[0]);
          }
        }}>
          <UploadCloud size={23} aria-hidden="true" /><span><strong>{file ? file.name : 'CSV dosyası seçin'}</strong><span>{file ? `${(file.size / 1024).toFixed(1)} KB` : 'Dosyayı buraya bırakabilir veya bilgisayarınızdan seçebilirsiniz.'}</span></span>
          <input aria-label="CSV dosyası" id="file" name="file" ref={fileInput} type="file" accept=".csv,text/csv" onChange={(event) => setFile(event.target.files?.[0])} required />
        </label>
        {error && <Notice>{error}</Notice>}
        <button className="button primary" type="submit" disabled={busy || !file}><FileUp size={16} aria-hidden="true" /> {busy ? 'Yükleniyor…' : 'Dosyayı yükle'}</button>
      </form>
    </Panel>}
    {canWrite && integrations.data?.soap && <Panel title="SOAP sağlayıcı raporu">
      <form className="panel-body upload-form" onSubmit={pullSoap}>
        <div><label htmlFor="soapDate">SOAP tarihi</label><input id="soapDate" name="soapDate" type="date" required /></div>
        {soapError && <Notice>{soapError}</Notice>}
        <button className="button secondary" type="submit" disabled={soapBusy}>{soapBusy ? 'Rapor alınıyor…' : 'SOAP raporunu al'}</button>
      </form>
    </Panel>}
    <Panel title="Yüklenen dosyalar">
      {imports.error ? <LoadError {...imports} error={imports.error} /> : !imports.data ? <Waiting /> : <ImportsTable imports={newestFirst(imports.data)} />}
    </Panel>
  </>;
}

export function RetryJob({ status, retry, refresh }: {
  status: ImportRecord['status'];
  retry: () => Promise<unknown>;
  refresh: () => void;
}) {
  const [pending, setPending] = useState(false);
  const [error, setError] = useState('');

  async function submit() {
    setPending(true);
    setError('');
    try {
      await retry();
      refresh();
    } catch (failure) {
      setError(messageOf(failure));
    } finally { setPending(false); }
  }

  if (status !== 'FAILED' && status !== 'RECOVERY_REQUIRED') return null;
  return <div className="retry-actions">
    {error && <Notice>{error}</Notice>}
    <button className="button secondary" type="button" disabled={pending} onClick={() => void submit()}>
      <RefreshCw size={15} aria-hidden="true" /> {pending ? 'Sıraya alınıyor…' : 'İşi yeniden başlat'}
    </button>
  </div>;
}

export function UploadDetail({ id, reviewer, reused }: { id: Id; reviewer: boolean; reused: boolean }) {
  const queryClient = useQueryClient();
  const record = useDataQuery(keys.imports.detail(id), (signal) => api.import(id, signal), { hasActiveWork: oneJobActive });
  const item = record.data;
  const showErrors = Boolean(item && (item.rejectedRows > 0 || item.status === 'FAILED'));
  const errorRows = useDataQuery(keys.imports.errors(id), (signal) => api.importErrors(id, signal), { enabled: showErrors });

  async function retryImport() {
    const updated = await api.retryImport(id);
    queryClient.setQueryData(keys.imports.detail(id), updated);
    void queryClient.invalidateQueries({ queryKey: keys.imports.list });
  }
  return <>
    <Link to="/imports" className="plain-link back-link"><ArrowLeft size={16} aria-hidden="true" /> Dosyalar</Link>
    <PageHeading eyebrow="İçe aktarma" title={item?.filename ?? 'Dosya ayrıntısı'} description={item ? `${sourceLabel(item.source)} · ${item.origin ?? 'CSV'} · ${formatDate(item.reportDate)}` : 'Dosyanın durumu ve satır sonuçları.'}
      actions={item && canReconcileImport(item) && <Link to="/runs/new" className="button primary"><Plus size={16} aria-hidden="true" /> Yeni mutabakat</Link>} />
    {reused && <Notice positive>Bu dosya zaten yüklenmişti. Önceki sonuç açıldı.</Notice>}
    {record.error ? <LoadError {...record} error={record.error} /> : !item ? <Waiting /> : <>
      <Panel title={item.status === 'COMPLETED' && item.rejectedRows > 0 ? "Kontrol tamamlandı" : "İşleme durumu"} actions={<ImportStatus record={item} />}>
        <div className="panel-body">
          <dl className="metrics">
            {[['Toplam satır', item.totalRows], ['Kabul edilen', item.acceptedRows], ['Reddedilen', item.rejectedRows], ['Tekrar eden', item.duplicateRows], ['Karantinaya alınan geçerli satır', Math.max(0, item.totalRows - item.acceptedRows - item.rejectedRows - item.duplicateRows)]].filter(([label, value]) => label !== 'Karantinaya alınan geçerli satır' || value).map(([label, value]) => <div key={label}><dt>{label}</dt><dd>{value ?? 0}</dd></div>)}
          </dl>
          {item.error && <Notice>{item.error}</Notice>}
          {item.status === 'COMPLETED' && item.rejectedRows > 0 && <Notice>Bu dosyada reddedilen satırlar var. Düzeltip yeni dosya yükledikten sonra mutabakat çalıştırabilirsiniz.</Notice>}
          {reviewer && <RetryJob status={item.status} retry={retryImport} refresh={record.refresh} />}
          {jobActive(item.status) && <Waiting />}
        </div>
      </Panel>
      {showErrors && <Panel title="Satır sorunları">
        {errorRows.error ? <LoadError {...errorRows} error={errorRows.error} /> : !errorRows.data ? <Waiting /> :
          errorRows.data.length ? <Table headers={['Satır', 'Kod', 'Açıklama']}>{errorRows.data.map((row) => <tr key={`${row.lineNumber}-${row.code}`}><td>{row.lineNumber}</td><td>{row.code}</td><td>{row.message}</td></tr>)}</Table> : <Empty title="Satır ayrıntısı yok" />}
      </Panel>}
    </>}
  </>;
}

export function NewRunPage({ search, canWrite }: { search: string; canWrite: boolean }) {
  const queryClient = useQueryClient();
  const imports = useDataQuery(keys.imports.list, api.imports, { hasActiveWork: importsActive });
  const params = new URLSearchParams(search);
  const [posId, setPosId] = useState(params.get('pos') ?? '');
  const [providers, setProviders] = useState<string[]>(params.getAll('provider'));
  const [error, setError] = useState('');
  const [submitting, setSubmitting] = useState(false);
  const completed = imports.data?.filter(canReconcileImport) ?? [];
  const pos = completed.filter((item) => item.source === 'POS');
  const selectedPos = pos.find((item) => sameId(item.id, posId));
  const firstProviderDate = selectedPos ? datePlusDays(selectedPos.reportDate, 1) : '';
  const lastProviderDate = selectedPos ? datePlusDays(selectedPos.reportDate, 14) : '';
  const availableProviders = completed.filter((item) => item.source === 'PROVIDER' && firstProviderDate &&
    item.reportDate >= firstProviderDate && item.reportDate <= lastProviderDate);
  const selectedProviders = availableProviders.filter((item) => providers.includes(String(item.id)));
  const ready = Boolean(selectedPos && selectedProviders.some((item) => item.reportDate === firstProviderDate));

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!selectedPos || !ready) return;
    setError('');
    setSubmitting(true);
    try {
      const created = await api.createRun(selectedPos.reportDate, selectedPos.id, selectedProviders.map((item) => item.id));
      queryClient.setQueryData(keys.runs.detail(created.id), created);
      void queryClient.invalidateQueries({ queryKey: keys.runs.list });
      navigate(`/runs/${created.id}`);
    } catch (failure) { setError(messageOf(failure)); }
    finally { setSubmitting(false); }
  }

  return <>
    <Link to="/" className="plain-link back-link"><ArrowLeft size={16} aria-hidden="true" /> Genel bakış</Link>
    <PageHeading eyebrow="Mutabakat" title="Yeni mutabakat" description="Bir iş gününün kasa kaydını ve ilgili sağlayıcı raporlarını seçin." />
    <Panel title="Kaynak seçimi">
      {!canWrite ? <Empty title="Mutabakat oluşturma yetkiniz yok" /> : imports.error ? <LoadError {...imports} error={imports.error} /> : !imports.data ? <Waiting /> :
        !pos.length ? <Empty title="Tamamlanan kasa dosyası bulunmuyor"><Link className="plain-link" to="/imports">Dosya yüklemeye git <ArrowRight size={16} aria-hidden="true" /></Link></Empty> :
        <form className="panel-body run-form" onSubmit={submit}>
          <label htmlFor="posId">Kasa dosyası</label>
          <select id="posId" value={posId} onChange={(event) => { setPosId(event.target.value); setProviders([]); }} required>
            <option value="">Kasa dosyası seçin</option>
            {pos.map((item) => <option key={item.id} value={String(item.id)}>{item.filename} · {formatDate(item.reportDate)}</option>)}
          </select>
          <fieldset><legend>Sağlayıcı raporları</legend>
            {availableProviders.length ? availableProviders.map((item) => <label className="checkbox-row" key={item.id}>
              <input type="checkbox" checked={providers.includes(String(item.id))} onChange={(event) => {
                const checked = event.target.checked;
                setProviders((old) => {
                  if (!checked) return old.filter((value) => !sameId(value, item.id));
                  const idsOnDate = availableProviders.filter((record) => record.reportDate === item.reportDate).map((record) => String(record.id));
                  return [...old.filter((value) => !idsOnDate.includes(value)), String(item.id)];
                });
              }} />
              <span><strong>{item.filename}</strong><small>{formatDate(item.reportDate)}</small></span>
            </label>) : <p className="muted">Bu iş günü için tamamlanmış sağlayıcı raporu bulunamadı.</p>}
            {selectedPos && <p className="muted">İlk ödeme raporu {formatDate(firstProviderDate)} tarihli olmalı. Her gün için bir dosya seçin.</p>}
          </fieldset>
          {error && <Notice>{error}</Notice>}
          <button type="submit" className="button primary" disabled={submitting || !ready}><Scale size={17} aria-hidden="true" /> {submitting ? 'Başlatılıyor…' : 'Mutabakatı çalıştır'}</button>
        </form>}
    </Panel>
  </>;
}

export function RunDetail({ id, reviewer, canWrite }: { id: Id; reviewer: boolean; canWrite: boolean }) {
  const queryClient = useQueryClient();
  const result = useDataQuery(keys.runs.detail(id), (signal) => api.run(id, signal), { hasActiveWork: oneJobActive });
  const run = result.data;

  useEffect(() => {
    if (run?.status === 'COMPLETED') {
      void queryClient.invalidateQueries({ queryKey: keys.cases.all });
      void queryClient.invalidateQueries({ queryKey: keys.runs.list });
    }
  }, [queryClient, run?.status]);

  async function retryRun() {
    const updated = await api.retryRun(id);
    queryClient.setQueryData(keys.runs.detail(id), updated);
    void queryClient.invalidateQueries({ queryKey: keys.runs.list });
  }
  const params = new URLSearchParams();
  if (run) {
    params.set('pos', String(run.posImportId));
    run.providerImportIds?.forEach((value) => params.append('provider', String(value)));
  }
  return <>
    <Link to="/history" className="plain-link back-link"><ArrowLeft size={16} aria-hidden="true" /> İşlem geçmişi</Link>
    <PageHeading eyebrow="Mutabakat sonucu" title={run ? formatDate(run.businessDate) : 'Mutabakat ayrıntısı'} description="Beklenen ve bildirilen hakedişi, bu çalıştırmanın sonuçlarıyla inceleyin."
      actions={canWrite && run?.status === 'COMPLETED' && <Link className="button secondary" to={`/runs/new?${params}`}><Plus size={17} aria-hidden="true" /> Yeni raporla çalıştır</Link>} />
    {result.error ? <LoadError {...result} error={result.error} /> : !run ? <Waiting /> : <>
      <StatCards run={run} reviewMetric={{ label: 'İnceleme kaydı', value: String(run.caseCount ?? 0) }} />
      <Panel title="Çalıştırma durumu" actions={<JobBadge status={run.status} />}>
        <div className="panel-body">
          <dl className="metrics"><div><dt>İş günü</dt><dd>{formatDate(run.businessDate)}</dd></div><div><dt>Eşleşen hareket</dt><dd>{run.matchedCount ?? 0}</dd></div><div><dt>İnceleme kaydı</dt><dd>{run.caseCount ?? 0}</dd></div></dl>
          {run.error && <Notice>{run.error}</Notice>}
          {reviewer && <RetryJob status={run.status} retry={retryRun} refresh={result.refresh} />}
          {jobActive(run.status) && <Waiting />}
          {canWrite && run.status === 'COMPLETED' && run.providerImportIds?.[0] && <Link className="button secondary" to={`/bank?provider=${run.providerImportIds[0]}`}>Bankada kontrol et</Link>}
          {run.status === 'COMPLETED' && <Link to={`/cases?runId=${run.id}`} className="button primary"><ListFilter size={16} aria-hidden="true" /> Bu çalıştırmanın farkları</Link>}
        </div>
      </Panel>
    </>}
  </>;
}

function CasesTable({ cases }: { cases: ReviewCase[] }) {
  if (!cases.length) return <Empty title="Kriterlere uyan fark yok">Farklı bir durum veya şube seçebilirsiniz.</Empty>;
  return <Table headers={['Referans', 'Şube', 'Neden', 'Fark', 'Durum', 'Ayrıntı']}>{cases.map((item) => <tr key={item.id}>
    <td className="cell-main">{item.reference ?? 'Toplu ödeme'}</td><td>{item.branch ?? '—'}</td><td>{reasonLabel(item.reason)}</td>
    <td className="money">{formatMoney(item.differenceMinor)}</td><td><CaseBadge status={item.status} /></td>
    <td><Link to={`/cases/${item.id}`} className="row-arrow" label={`${item.reference ?? 'Toplu ödeme'} ayrıntısı`}><ArrowRight size={17} aria-hidden="true" /></Link></td>
  </tr>)}</Table>;
}

export function CasesPage({ search }: { search: string }) {
  const params = new URLSearchParams(search);
  const pageSize = 25;
  const rawOffset = Number(params.get('offset') ?? 0);
  const offset = Number.isSafeInteger(rawOffset) && rawOffset >= 0 ? rawOffset : 0;
  const request = new URLSearchParams(search);
  request.set('limit', String(pageSize));
  request.set('offset', String(offset));
  const cases = useDataQuery(keys.cases.list(request), (signal) => api.casePage(request, signal));

  function pageUrl(next: number) {
    const query = new URLSearchParams(params);
    if (next > 0) query.set('offset', String(next));
    else query.delete('offset');
    return query.size ? `/cases?${query}` : '/cases';
  }

  function filter(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const data = new FormData(event.currentTarget);
    for (const name of ['status', 'branch']) {
      const value = String(data.get(name) ?? '').trim();
      if (value) params.set(name, value);
      else params.delete(name);
    }
    params.delete('offset');
    navigate(params.size ? `/cases?${params}` : '/cases');
  }

  return <>
    <PageHeading eyebrow="Operasyon" title="Fark inceleme" description="Farkları kaynağına kadar izleyin ve kanıta dayalı karar verin." />
    <Panel title="İnceleme kayıtları" actions={params.has('runId') && <Link className="plain-link" to="/cases">Tüm çalıştırmalar</Link>}>
      <form className="filter-bar" key={search} onSubmit={filter}>
        <div><label htmlFor="caseFilter">Durum</label><select id="caseFilter" name="status" defaultValue={params.get('status') ?? ''}>
          <option value="">Tüm durumlar</option>{Object.entries(caseStatuses).map(([value, label]) => <option key={value} value={value}>{label}</option>)}
        </select></div>
        <div><label htmlFor="branchFilter">Şube kodu</label><input id="branchFilter" name="branch" placeholder="Örn. CANKAYA" defaultValue={params.get('branch') ?? ''} /></div>
        <button className="button secondary" type="submit"><ListFilter size={16} aria-hidden="true" /> Filtrele</button>
        {search && <Link className="plain-link" to="/cases">Temizle</Link>}
      </form>
      {cases.error ? <LoadError {...cases} error={cases.error} /> : !cases.data ? <Waiting /> : <>
        <CasesTable cases={cases.data.items} />
        {(offset > 0 || cases.data.nextOffset !== undefined) && <nav className="pagination" aria-label="Fark sayfaları">
          {offset > 0 && <Link className="button secondary small" to={pageUrl(Math.max(0, offset - pageSize))}><ArrowLeft size={15} aria-hidden="true" /> Önceki sayfa</Link>}
          {cases.data.nextOffset !== undefined && <Link className="button secondary small" to={pageUrl(cases.data.nextOffset)}>Sonraki sayfa <ArrowRight size={15} aria-hidden="true" /></Link>}
        </nav>}
      </>}
    </Panel>
  </>;
}

function EvidenceCard({ source, records }: { source: Source; records: Evidence[] }) {
  return <section className="evidence-card">
    <h3><FileText size={16} aria-hidden="true" /> {sourceLabel(source)}</h3>
    {!records.length ? <div className="evidence-empty"><Inbox size={20} aria-hidden="true" /> İlgili kaynak satırı bulunamadı.</div> :
      records.map((item, index) => <dl className="evidence-row" key={`${item.filename}-${item.lineNumber}-${index}`}>
        <div><dt>Dosya</dt><dd>{item.filename}</dd></div><div><dt>Satır</dt><dd>{item.lineNumber}</dd></div>
        <div><dt>Referans</dt><dd>{item.reference || '—'}</dd></div><div><dt>Tutar</dt><dd className="money">{formatMoney(item.amountMinor)}</dd></div>
        {item.payoutId && <div><dt>Ödeme grubu</dt><dd>{item.payoutId}</dd></div>}
      </dl>)}
  </section>;
}

export function CaseDetail({ id, reviewer }: { id: Id; reviewer: boolean }) {
  const queryClient = useQueryClient();
  const detail = useDataQuery(keys.cases.detail(id), (signal) => api.case(id, signal));
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState('');
  const current = detail.data;
  const evidence = current?.sourceEvidence ?? [];
  const history = current?.history ?? [];

  async function close(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!current) return;
    const data = new FormData(event.currentTarget);
    const reason = String(data.get('reason') ?? '').trim();
    if (reason.length < 3) {
      setError('Lütfen en az üç karakterlik bir karar gerekçesi girin.');
      return;
    }
    setSaving(true);
    setError('');
    try {
      const updated = await api.decide(id, current.version, reason);
      await queryClient.cancelQueries({ queryKey: keys.cases.detail(id) });
      queryClient.setQueryData(keys.cases.detail(id), updated);
      void queryClient.invalidateQueries({ queryKey: keys.cases.lists });
    } catch (failure) {
      setError(messageOf(failure));
      if (failure instanceof ApiError && (failure.status === 409 || failure.status === 412)) detail.refresh();
    } finally { setSaving(false); }
  }

  return <>
    <Link to="/cases" className="plain-link back-link"><ArrowLeft size={16} aria-hidden="true" /> Fark inceleme</Link>
    <PageHeading eyebrow="İnceleme kaydı" title={current?.reference ?? 'Fark ayrıntısı'} description={current ? [current.branch, reasonLabel(current.reason)].filter(Boolean).join(' · ') : 'Kaynak kayıtları ve karar geçmişi.'} actions={current && <CaseBadge status={current.status} />} />
    {detail.error ? <LoadError {...detail} error={detail.error} /> : !current ? <Waiting /> : <>
      {current.status === 'EVIDENCE_FOUND' && <Notice positive>Sonraki ödeme raporunda kanıt bulundu. Kayıtlar incelemeye hazır.</Notice>}
      {current.status === 'CLOSED' && <Notice positive>İnceleme kapatıldı.</Notice>}
      <Panel title="Fark özeti">
        <div className="panel-body"><dl className="metrics">
          <div><dt>Beklenen</dt><dd>{formatMoney(current.expectedMinor)}</dd></div>
          <div><dt>Bildirilen</dt><dd>{formatMoney(current.reportedMinor)}</dd></div>
          <div><dt>Fark</dt><dd>{formatMoney(current.differenceMinor)}</dd></div>
        </dl></div>
      </Panel>
      <Panel title="Kaynak kanıtı" subtitle="İlgili kaynak dosyalarını, satırları ve işlem referanslarını karşılaştırın.">
        <div className="evidence-grid panel-body"><EvidenceCard source="POS" records={evidence.filter((item) => item.source === 'POS')} /><EvidenceCard source="PROVIDER" records={evidence.filter((item) => item.source === 'PROVIDER')} /></div>
      </Panel>
      <div className="dashboard-columns equal-columns">
        <Panel title="Karar geçmişi">{history.length ? <ol className="history-list">{history.map((entry, index) => <li key={`${entry.createdAt}-${index}`}>
          <div><strong>{caseStatuses[entry.status as CaseStatus] ?? entry.status}</strong><small>{formatDate(entry.createdAt, true)}</small></div><p>{entry.reason}</p><small>{entry.actor}</small>
        </li>)}</ol> : <Empty title="Karar geçmişi henüz yok" />}</Panel>
        {reviewer && current.status !== 'CLOSED' && <Panel title="İncelemeyi kapat" subtitle="Kararın gerekçesini finansal denetim kaydına ekleyin.">
          <form className="panel-body decision-form" onSubmit={close}>
            <label htmlFor="decisionReason">Karar gerekçesi</label>
            <textarea id="decisionReason" name="reason" placeholder="Örn. Sonraki ödeme grubunda aynı referans doğrulandı." rows={4} required minLength={3} maxLength={500} />
            {error && <Notice>{error}</Notice>}
            <button className="button primary" type="submit" disabled={saving}><Check size={16} aria-hidden="true" /> {saving ? 'Kaydediliyor…' : 'Vakayı kapat'}</button>
          </form>
        </Panel>}
      </div>
    </>}
  </>;
}

export function HistoryPage() {
  const runs = useDataQuery(keys.runs.list, api.runs, { hasActiveWork: runsActive });
  const imports = useDataQuery(keys.imports.list, api.imports, { hasActiveWork: importsActive });
  return <>
    <PageHeading eyebrow="Kayıtlar" title="İşlem geçmişi" description="Yüklenen dosyaları ve oluşturulan mutabakat çalıştırmalarını izleyin." />
    <Panel title="Mutabakat çalıştırmaları">{runs.error ? <LoadError {...runs} error={runs.error} /> : !runs.data ? <Waiting /> : <RunsTable runs={newestFirst(runs.data)} />}</Panel>
    <Panel title="Dosya geçmişi">{imports.error ? <LoadError {...imports} error={imports.error} /> : !imports.data ? <Waiting /> : <ImportsTable imports={newestFirst(imports.data)} />}</Panel>
  </>;
}
