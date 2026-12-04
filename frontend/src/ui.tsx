import { useSyncExternalStore } from 'react';
import { useQuery } from '@tanstack/react-query';
import type { QueryKey } from '@tanstack/react-query';
import type { ReactNode } from 'react';
import { AlertCircle, ArrowUpDown, CircleCheck, FileSearch, LoaderCircle } from 'lucide-react';
import { caseStatuses, jobStatuses } from './model';
import type { CaseStatus, JobStatus } from './model';

export const routeEvent = 'settlement:navigate';
const locationSnapshot = () => window.location.pathname + window.location.search;
function watchLocation(callback: () => void) {
  window.addEventListener('popstate', callback);
  window.addEventListener(routeEvent, callback);
  return () => {
    window.removeEventListener('popstate', callback);
    window.removeEventListener(routeEvent, callback);
  };
}

export const useLocation = () => useSyncExternalStore(watchLocation, locationSnapshot);

export function navigate(to: string, replace = false) {
  if (to === locationSnapshot()) return;
  const samePage = to.split('?')[0] === window.location.pathname;
  if (replace) window.history.replaceState(null, '', to);
  else window.history.pushState(null, '', to);
  if (!samePage) window.scrollTo(0, 0);
  window.dispatchEvent(new Event(routeEvent));
}

export function Link({ to, children, className, label }: {
  to: string;
  children: ReactNode;
  className?: string;
  label?: string;
}) {
  return <a href={to} title={label} aria-label={label} className={className} onClick={(event) => {
    if (event.button !== 0 || event.metaKey || event.altKey || event.shiftKey || event.ctrlKey) return;
    event.preventDefault();
    navigate(to);
  }}>{children}</a>;
}

export function useDataQuery<T>(key: QueryKey, loader: (signal: AbortSignal) => Promise<T>, options?: {
  hasActiveWork?: (result: T) => boolean;
  enabled?: boolean;
}) {
  const query = useQuery({
    queryKey: key,
    queryFn: ({ signal }) => loader(signal),
    enabled: options?.enabled,
    refetchInterval: ({ state }) => state.data !== undefined && options?.hasActiveWork?.(state.data) ? 2000 : false,
  });
  return { data: query.data, error: query.error ? messageOf(query.error) : undefined, refresh: () => void query.refetch() };
}

export function messageOf(failure: unknown) {
  if (failure instanceof TypeError) return 'Sunucuya bağlanılamadı. Bağlantıyı kontrol edip tekrar deneyin.';
  return failure instanceof Error ? failure.message : 'İşlem tamamlanamadı.';
}

export function Brand() {
  return <div className="brand"><span className="brand-icon"><ArrowUpDown size={17} aria-hidden="true" /></span><span>Settlement <b>Desk</b></span></div>;
}

export function PageHeading({ eyebrow, title, description, actions }: {
  eyebrow: string;
  title: string;
  description: string;
  actions?: ReactNode;
}) {
  return <div className="page-heading">
    <div><div className="eyebrow">{eyebrow}</div><h1>{title}</h1><p>{description}</p></div>
    {actions && <div className="heading-actions">{actions}</div>}
  </div>;
}

export function Panel({ title, subtitle, actions, children }: {
  title: string;
  subtitle?: string;
  actions?: ReactNode;
  children: ReactNode;
}) {
  return <section className="panel">
    <div className="panel-heading"><div><h2>{title}</h2>{subtitle && <p>{subtitle}</p>}</div>{actions}</div>
    {children}
  </section>;
}

export function JobBadge({ status }: { status: JobStatus }) {
  return <span className={`badge badge-${status.toLowerCase()}`}>{jobStatuses[status] ?? status}</span>;
}

export function CaseBadge({ status }: { status: CaseStatus }) {
  return <span className={`badge badge-${status.toLowerCase()}`}>{caseStatuses[status] ?? status}</span>;
}

export function Notice({ children, positive = false }: { children: ReactNode; positive?: boolean }) {
  return <div className={`notice${positive ? ' notice-positive' : ''}`} role={positive ? 'status' : 'alert'}>
    {positive ? <CircleCheck size={17} aria-hidden="true" /> : <AlertCircle size={17} aria-hidden="true" />}
    <span>{children}</span>
  </div>;
}

export function Waiting() {
  return <div className="waiting" role="status"><LoaderCircle size={18} className="spinner" aria-hidden="true" /> Yükleniyor…</div>;
}

export function Empty({ title, children }: { title: string; children?: ReactNode }) {
  return <div className="empty"><div className="empty-icon"><FileSearch size={22} aria-hidden="true" /></div><strong>{title}</strong>{children && <p>{children}</p>}</div>;
}
