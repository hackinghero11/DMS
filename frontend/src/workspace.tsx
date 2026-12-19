import { createContext, useContext, useEffect, useRef, useState } from 'react';
import type { ReactNode } from 'react';
import { Link, useLocation, useNavigate } from 'react-router-dom';
import { Activity, Trash2, Building2, ShieldCheck, CheckCircle2, ChevronDown, ChevronsUpDown, Files, FolderOpen, KeyRound,
  LogOut, Menu, Moon, PanelLeft, RefreshCw, Search, Sun, UserRound, Users, X } from 'lucide-react';
import { authorizedRequest, logout, type User } from './auth-api';

export function preference(key: string, fallback: string) {
  try { return localStorage.getItem('folio.' + key) ?? fallback; } catch { return fallback; }
}
export function remember(key: string, value: string) {
  try { localStorage.setItem('folio.' + key, value); } catch { /* Preferences are optional. */ }
}

export function Modal({ title, close, children, panel = false, busy = false }: {
  title: string; close: () => void; children: ReactNode; panel?: boolean; busy?: boolean
}) {
  const ref = useRef<HTMLDialogElement>(null);
  useEffect(() => {
    const el = ref.current!;
    el.showModal();
    return () => el.close();
  }, []);
  return <dialog className={panel ? 'panel' : ''} aria-labelledby="action-title" ref={ref}
    onCancel={e => { e.preventDefault(); if (!busy) close(); }}>
    <div className="share-header"><h2 id="action-title">{title}</h2>
      <button className="icon" disabled={busy} onClick={close} aria-label="Close action"><X /></button>
    </div>{children}
  </dialog>;
}

const Workspace = createContext({ query: '', notify: (_text: string) => {} });
export const useWorkspace = () => useContext(Workspace);
export function Brand() {
  return <Link className="brand" aria-label="Folio" to="/dashboard"><svg width="32" height="32" viewBox="0 0 32 32" aria-hidden="true">
    <path fill="#47c39c" d="M3 7q0-4 4-4h8l4 4h9v17H3z"/>
    <path fill="#108461" d="M3 11h27l-4 15q-.6 3-4 3H6q-3 0-3-3Z"/>
    <path fill="#fff" d="M10 15h13l-1 3H10zm0 6h9l-1 3h-8z"/>
  </svg>Folio</Link>;
}
export function Theme() {
  const [dark, setDark] = useState(document.documentElement.dataset.theme === 'dark');
  return <button className="icon" aria-label={dark ? 'Light theme' : 'Dark theme'} onClick={() => {
    const value = dark ? 'light' : 'dark';
    document.documentElement.dataset.theme = value;
    remember('theme', value);
    setDark(!dark);
  }}>{dark ? <Sun/> : <Moon/>}</button>;
}
export function AuthFrame({ children }: {children: ReactNode}) {
  return <div className="auth"><div className="auth-column"><header><Brand/><Theme/></header>{children}</div>
    <aside className="illustration" aria-hidden="true"><div className="orbit"/>
      <div className="art-folder"><i/><i/><i/><div><KeyRound size={46}/></div></div>
      <strong>Your files, in good hands.</strong><p>Private by default. Shared on your terms.</p>
    </aside></div>;
}

export function Shell({ user, signOut, children }: { user: User; signOut: () => void; children: ReactNode }) {
  const location = useLocation();
  const navigate = useNavigate();
  const org = location.pathname.match(/^\/organizations\/([a-f0-9-]{36})(?:\/|$)/i)?.[1];
  const root = '/organizations/' + org;
  const files = root + '/files';
  const shared = new URLSearchParams(location.search).get('shared') === 'true';
  const [canAudit, setCanAudit] = useState(false);
  const [name, setName] = useState('');
  const [collapsed, setCollapsed] = useState(preference('sidebar','open') === 'closed');
  const [mobile, setMobile] = useState(false);
  const [menu, setMenu] = useState(false);
  const account = useRef<HTMLDivElement>(null);
  const search = useRef<HTMLInputElement>(null);
  const [query, setQuery] = useState('');
  const [draft, setDraft] = useState('');
  const [revision, refresh] = useState(0);
  const [toast, setToast] = useState<{text: string}>();
  const notify = (text: string) => setToast({text});
  useEffect(() => {
    if (!toast) return;
    const timer = setTimeout(() => setToast(undefined), 3300);
    return () => clearTimeout(timer);
  }, [toast]);
  useEffect(() => {
    if (!org) return;
    let stale = false;
    authorizedRequest<{name: string;role:string}>('/api/v1' + root).then(x => { if (!stale) { setName(x.name); setCanAudit(x.role==='OWNER'); } },
      () => { if (!stale) setName(''); });
    return () => { stale = true; };
  }, [org, root, revision, location.pathname]);
  useEffect(() => {
    setMobile(false); setMenu(false);
    if (location.pathname !== files || new URLSearchParams(location.search).has('folder')) { setDraft(''); setQuery(''); }
  }, [location, files]);
  useEffect(() => {
    function key(e: KeyboardEvent) {
      if (e.key === 'Escape') setMenu(false);
      if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === 'k' && search.current && !document.querySelector('dialog[open]')) {
        e.preventDefault(); search.current.focus(); search.current.select();
      }
    }
    function outside(e: Event) { if (!account.current?.contains(e.target as Node)) setMenu(false); }
    document.addEventListener('keydown', key);
    document.addEventListener('pointerdown', outside);
    return () => { document.removeEventListener('keydown', key); document.removeEventListener('pointerdown', outside); };
  }, []);
  function clear() { setDraft(''); setQuery(''); }
  const nav = <nav aria-label="Workspace" onClick={clear}>
    <Link className="switcher" aria-label={org ? 'Switch organization' : 'Organizations'} title="Switch organization" to="/organizations">
      <span className="org-mark"><Building2/></span><span>{name || 'Organizations'}<small>{org ? 'Switch organization' : 'Choose workspace'}</small></span><ChevronsUpDown/>
    </Link>
    {org && name && <>
      <small>Workspace</small>
      <Link title="My files" aria-label="My files" className={location.pathname === files && !shared ? 'active' : ''} to={files}><FolderOpen/><span>My files</span></Link>
      <Link title="Shared with me" aria-label="Shared with me" className={shared ? 'active' : ''} to={files + '?shared=true'}><Users/><span>Shared with me</span></Link>
      <Link title="Activity" aria-label="Activity" className={location.pathname===root+'/activity'?'active':''} to={root+'/activity'}><Activity/><span>Activity</span></Link>
      <Link title="Recycle bin" aria-label="Recycle bin" className={location.pathname===root+'/trash'?'active':''} to={root+'/trash'}><Trash2/><span>Recycle bin</span></Link>
      <small>Organization</small>
      <Link title="People & teams" aria-label="People & teams" className={location.pathname === root ? 'active' : ''} to={root}><Building2/><span>People & teams</span></Link>
      {canAudit && <Link title="Audit log" aria-label="Audit log" className={location.pathname === root+'/audit' ? 'active':''} to={root+'/audit'}><ShieldCheck/><span>Audit log</span></Link>}
    </>}
    {!org && <Link title="New workspace" aria-label="New workspace" to="/organizations/new"><Files/><span>New workspace</span></Link>}
    <Link className={'bottom ' + (location.pathname === '/dashboard' ? 'active' : '')} title="My account" aria-label="My account" to="/dashboard"><UserRound/><span>My account</span></Link>
  </nav>;
  return <Workspace.Provider value={{query, notify}}>
    <div className={'shell' + (collapsed ? ' compact' : '')}>
      <aside className="rail"><Brand/>{nav}</aside>
      {mobile && <Modal title="Folio" close={() => setMobile(false)}>{nav}</Modal>}
      <div className="work">
        <header className="bar">
          <button className="icon mobile" aria-label="Open navigation" onClick={() => setMobile(true)}><Menu/></button>
          <button className="icon desktop" aria-label={collapsed ? 'Expand sidebar' : 'Collapse sidebar'} onClick={() => {
            remember('sidebar', collapsed ? 'open' : 'closed'); setCollapsed(!collapsed);
          }}><PanelLeft/></button>
          {org ? <form className="search" role="search" onSubmit={e => {
            e.preventDefault(); setQuery(draft.trim()); navigate(files + (shared ? '?shared=true' : ''));
          }}><button className="icon" aria-label="Search"><Search/></button>
            <input aria-label="Search filenames" type="text" maxLength={200} placeholder={shared ? 'Search shared files' : 'Search files'} ref={search}
              value={draft} onChange={e => setDraft(e.target.value)} onKeyDown={e => { if (e.key === 'Escape') clear(); }}/>
            {draft || query ? <button type="button" className="icon" aria-label="Clear search" onClick={clear}><X/></button> : <kbd>{navigator.platform.includes('Mac') ? '⌘ K' : 'Ctrl K'}</kbd>}
          </form> : <strong>Workspace</strong>}
          <div className="spacer"/>
          <button className="icon" title="Refresh workspace" aria-label="Refresh workspace" onClick={() => {setName(''); refresh(n => n + 1);}}><RefreshCw/></button>
          <Theme/>
          <div className="account" ref={account} onBlur={e => {
            if (!e.currentTarget.contains(e.relatedTarget)) setMenu(false);
          }}>
            <button className="icon" aria-label="Account menu" aria-expanded={menu} onClick={() => setMenu(!menu)}>
              <span className="avatar">{user.email.slice(0,2).toUpperCase()}</span><ChevronDown/>
            </button>
            {menu && <div className="pop"><strong>{user.email}</strong><Link to="/dashboard"><UserRound/>My account</Link>
              <button onClick={async () => { try { await logout(); signOut(); } catch { notify('Sign out failed. Please retry.'); } }}><LogOut/>Sign out</button></div>}
          </div>
        </header>
        <div key={revision}>{children}</div>
      </div>
      {toast && <div role="status" className="toast"><CheckCircle2/>{toast.text}<button className="icon" aria-label="Dismiss" onClick={() => setToast(undefined)}><X/></button></div>}
    </div>
  </Workspace.Provider>;
}
