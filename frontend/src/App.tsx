import { useEffect, useState } from 'react';
import type { FormEvent } from 'react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { ArrowRight, ArrowUpRight, ClipboardList, FileUp, History, Landmark, LayoutGrid, LogOut, ScanLine, ShieldCheck } from 'lucide-react';
import { api, ApiError } from './api';
import type { Session } from './model';
import { Brand, Link, Notice, Waiting, messageOf, navigate, useLocation } from './ui';
import { BankCasePage, BankImportPage, BankPage, BankRunPage } from './bank';
import { CaseDetail, CasesPage, HistoryPage, HomePage, ImportsPage, NewRunPage, RunDetail, UploadDetail } from './pages';

function Login({ onSession }: { onSession: (session: Session) => void }) {
  const [error, setError] = useState('');
  const [busy, setBusy] = useState(false);

  async function signIn(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const data = new FormData(event.currentTarget);
    setError('');
    setBusy(true);
    try {
      await api.login(String(data.get('username')), String(data.get('password')));
      onSession(await api.session());
    } catch (failure) {
      setError(failure instanceof ApiError && failure.status === 401 ? 'Kullanıcı adı veya parola hatalı.' : messageOf(failure));
    } finally {
      setBusy(false);
    }
  }

  return <div className="login-layout">
    <section className="login-brand">
      <Brand />
      <div className="login-hero">
        <div className="login-symbol"><ScanLine size={38} strokeWidth={1.5} aria-hidden="true" /></div>
        <h1>Tahsilattan<br />hakedişe.</h1>
        <p>Kasa kayıtlarını ve ödeme raporlarını karşılaştırın. Açık farkları kaynak satırından karar geçmişine kadar izleyin.</p>
      </div>
      <div className="login-foot"><ShieldCheck size={16} aria-hidden="true" /> Finans operasyonları çalışma alanı</div>
    </section>
    <main className="login-main">
      <div className="login-panel">
        <div className="eyebrow">Çalışma alanı</div>
        <h2>Oturum aç</h2>
        <p>Settlement Desk çalışma alanınıza erişin.</p>
        <form onSubmit={signIn}>
          <label htmlFor="username">Kullanıcı adı</label>
          <input id="username" name="username" autoComplete="username" required autoFocus />
          <label htmlFor="password">Parola</label>
          <input id="password" name="password" type="password" autoComplete="current-password" required />
          {error && <Notice>{error}</Notice>}
          <button className="button primary login-submit" type="submit" disabled={busy}>{busy ? 'Oturum açılıyor…' : 'Oturum aç'} <ArrowRight size={16} aria-hidden="true" /></button>
        </form>
      </div>
    </main>
  </div>;
}

const menu = [
  { path: '/', label: 'Genel bakış', icon: LayoutGrid },
  { path: '/imports', label: 'Dosya yükleme', icon: FileUp },
  { path: '/bank', label: 'Banka doğrulaması', icon: Landmark },
  { path: '/cases', label: 'Fark inceleme', icon: ClipboardList },
  { path: '/history', label: 'İşlem geçmişi', icon: History },
];

function Workspace({ session, onLogout }: { session: Session; onLogout: () => Promise<void> }) {
  const location = useLocation();
  const [logoutError, setLogoutError] = useState('');
  const [loggingOut, setLoggingOut] = useState(false);
  const [pathname, search = ''] = location.split('?');
  const reviewer = session.roles.some((role) => role === 'REVIEWER' || role === 'ROLE_REVIEWER');
  const canWrite = reviewer || session.roles.some((role) => role === 'OPERATOR' || role === 'ROLE_OPERATOR');
  const role = reviewer ? 'İncelemeci' : canWrite ? 'Operatör' : 'Görüntüleyici';

  async function logout() {
    setLoggingOut(true);
    setLogoutError('');
    try { await onLogout(); }
    catch (failure) {
      setLogoutError(messageOf(failure));
      setLoggingOut(false);
    }
  }

  const reused = new URLSearchParams(search).get('reused') === '1';
  let content;
  if (pathname === '/imports') content = <ImportsPage canWrite={canWrite} />;
  else if (pathname.startsWith('/imports/')) content = <UploadDetail key={pathname} id={pathname.slice(9)} reviewer={reviewer} reused={reused} />;
  else if (pathname === '/bank') content = <BankPage key={location} canWrite={canWrite} search={search} />;
  else if (pathname.startsWith('/bank/imports/')) content = <BankImportPage key={pathname} id={pathname.slice(14)} reviewer={reviewer} reused={reused} />;
  else if (pathname.startsWith('/bank/runs/')) content = <BankRunPage key={pathname} id={pathname.slice(11)} reviewer={reviewer} />;
  else if (pathname.startsWith('/bank/cases/')) content = <BankCasePage key={pathname} id={pathname.slice(12)} reviewer={reviewer} />;
  else if (pathname === '/cases') content = <CasesPage key={search} search={search} />;
  else if (pathname.startsWith('/cases/')) content = <CaseDetail key={pathname} id={pathname.slice(7)} reviewer={reviewer} />;
  else if (pathname === '/history') content = <HistoryPage />;
  else if (pathname === '/runs/new') content = <NewRunPage key={location} search={search} canWrite={canWrite} />;
  else if (pathname.startsWith('/runs/')) content = <RunDetail key={pathname} id={pathname.slice(6)} reviewer={reviewer} canWrite={canWrite} />;
  else content = <HomePage canWrite={canWrite} />;

  return <div className="workspace">
    <a className="skip-link" href="#main-content">İçeriğe geç</a>
    <aside className="sidebar">
      <Link to="/" className="brand-link"><Brand /></Link>
      <div className="nav-section">ÇALIŞMA ALANI</div>
      <nav aria-label="Ana menü">{menu.map(({ path, label, icon: Icon }) => {
        const active = path === '/' ? pathname === '/' || pathname.startsWith('/runs/') : pathname.startsWith(path);
        return <div key={path} className={active ? 'nav-item active' : 'nav-item'} aria-current={active ? 'page' : undefined}>
          <Link to={path}><Icon size={18} aria-hidden="true" /> <span>{label}</span></Link>
        </div>;
      })}</nav>
      <div className="sidebar-account">
        <div className="account-avatar">{session.username.slice(0, 2).toLocaleUpperCase('tr-TR')}</div>
        <div className="account-info"><strong>{session.username}</strong><span>{role}</span></div>
        <button className="icon-button logout-button" type="button" onClick={() => void logout()} disabled={loggingOut} aria-label="Oturumu kapat" title="Oturumu kapat"><LogOut size={18} aria-hidden="true" /></button>
      </div>
    </aside>
    <div className="main-shell">
      <header className="topbar">
        <span>Finans operasyonları <ArrowUpRight size={13} aria-hidden="true" /></span>
        <span className="environment"><i /> Yerel çalışma alanı</span>
      </header>
      <main id="main-content" className="main-content">{logoutError && <Notice>{logoutError}</Notice>}{content}</main>
    </div>
  </div>;
}

function AuthenticatedWorkspace({ session, onLogout }: { session: Session; onLogout: () => Promise<void> }) {
  const [queryClient] = useState(() => new QueryClient({
    defaultOptions: { queries: { retry: false } },
  }));

  return <QueryClientProvider client={queryClient}>
    <Workspace session={session} onLogout={onLogout} />
  </QueryClientProvider>;
}

export function App() {
  const [session, setSession] = useState<Session | null>();
  const [error, setError] = useState('');
  const [tryCount, setTryCount] = useState(0);

  useEffect(() => {
    let current = true;
    api.session().then((value) => {
      if (current) setSession(value);
    }).catch((failure) => {
      if (!current) return;
      if (failure instanceof ApiError && failure.status === 401) setSession(null);
      else setError(messageOf(failure));
    });
    const expire = () => setSession(null);
    window.addEventListener('settlement:session-expired', expire);
    return () => {
      current = false;
      window.removeEventListener('settlement:session-expired', expire);
    };
  }, [tryCount]);

  if (error) return <main className="standalone"><Notice>{error}</Notice><button className="button primary" onClick={() => { setError(''); setTryCount((count) => count + 1); }}>Tekrar dene</button></main>;
  if (session === undefined) return <main className="standalone"><Waiting /></main>;
  if (session === null) return <Login onSession={setSession} />;

  return <AuthenticatedWorkspace key={session.username} session={session} onLogout={async () => {
    try { await api.logout(); }
    catch (failure) { if (!(failure instanceof ApiError && failure.status === 401)) throw failure; }
    setSession(null);
    navigate('/', true);
  }} />;
}
