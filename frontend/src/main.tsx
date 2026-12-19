import { useEffect, useState } from 'react';
import type { FormEvent } from 'react';
import { createRoot } from 'react-dom/client';
import { BrowserRouter, Link, Navigate, Route, Routes, useLocation, useNavigate } from 'react-router-dom';
import { currentSession, currentUser, login, logout, register, RequestError } from './auth-api';
import type { User } from './auth-api';
import { OrganizationForm, OrganizationHome, OrganizationDashboard } from './organizations';
import { EmailAction } from './email-action';
import { Lifecycle, SharedLink } from './lifecycle';
import { AuditDashboard } from './governance';
import { DocumentExplorer } from './documents';
import '@fontsource-variable/inter/index.css';
import { Shell, AuthFrame, preference } from './workspace';
import { WorkspaceList } from './organizations';
import { ShieldCheck } from 'lucide-react';
import './style.css';

document.documentElement.dataset.theme = preference('theme','light');

type AuthState = { kind: 'loading' | 'anonymous' | 'unavailable' } | { kind: 'active'; user: User };

function App() {
  const [auth, setAuth] = useState<AuthState>({ kind: 'loading' });

  async function restore() {
    setAuth({ kind: 'loading' });
    try {
      setAuth({ kind: 'active', user: await currentUser() });
    } catch (error) {
      setAuth({ kind: error instanceof RequestError && error.status === 401 ? 'anonymous' : 'unavailable' });
    }
  }

  const location = useLocation();
  useEffect(() => {
    void restore();
    const end = () => setAuth({ kind: 'anonymous' });
    window.addEventListener('folio:end', end);
    return () => window.removeEventListener('folio:end', end);
  }, []);

  if (auth.kind === 'loading') return <main><p role="status">Checking your session…</p></main>;
  if (auth.kind === 'unavailable') {
    return <main><h1>Session unavailable</h1><p role="alert">Could not connect to the sign-in service.</p>
      <button onClick={() => void restore()}>Try again</button></main>;
  }

  const routes = <Routes>
    {(['forgot-password','resend-verification','verify-email','reset-password'] as const).map(mode =>
      <Route key={mode} path={'/' + mode} element={<EmailAction key={mode} mode={mode} onReset={() => setAuth({kind:'anonymous'})} />} />)}
    <Route path="/login" element={auth.kind === 'active' ? <Navigate to="/dashboard" replace /> :
      <CredentialsPage key="login" mode="login" onLogin={(user) => setAuth({ kind: 'active', user })} />} />
    <Route path="/register" element={auth.kind === 'active' ? <Navigate to="/dashboard" replace /> :
      <CredentialsPage key="register" mode="register" onLogin={(user) => setAuth({ kind: 'active', user })} />} />
    <Route path="/dashboard" element={auth.kind === 'active' ?
      <Dashboard user={auth.user} onLogout={() => setAuth({ kind: 'anonymous' })} onSessionChanged={() => void restore()} /> :
      <Navigate to="/login" replace />} />
    <Route path="/organizations" element={auth.kind === 'active' ? <OrganizationHome /> : <Navigate to="/login" replace />} />
    <Route path="/organizations/new" element={auth.kind === 'active' ? <OrganizationForm key="new" mode="new" /> : <Navigate to="/login" replace />} />
    <Route path="/organizations/join" element={auth.kind === 'active' ? <OrganizationForm key="join" mode="join" /> : <Navigate to="/login" replace />} />
    <Route path="/organizations/:org" element={auth.kind === 'active' ? <OrganizationDashboard /> : <Navigate to="/login" replace />} />
    <Route path="/share" element={<SharedLink key={auth.kind} signedIn={auth.kind==='active'}/>} />
    <Route path="/organizations/:org/trash" element={auth.kind==='active'?<Lifecycle key="trash" trash/>:<Navigate to="/login" replace/>}/>
    <Route path="/organizations/:org/activity" element={auth.kind==='active'?<Lifecycle key="activity"/>:<Navigate to="/login" replace/>}/>
    <Route path="/organizations/:org/audit" element={auth.kind === 'active' ? <AuditDashboard/> : <Navigate to="/login" replace />} />
    <Route path="/organizations/:org/files" element={auth.kind === 'active' ? <DocumentExplorer /> : <Navigate to="/login" replace />} />
    <Route path="*" element={<Navigate to={auth.kind === 'active' ? '/dashboard' : '/login'} replace />} />
  </Routes>;
  if (auth.kind !== 'active' || !/^\/(organizations|dashboard)(\/|$)/.test(location.pathname)) return <AuthFrame>{routes}</AuthFrame>;
  const workspace = location.pathname.split('/')[2];
  return <Shell key={auth.user.id + workspace} user={auth.user} signOut={() => setAuth({kind:'anonymous'})}>{routes}</Shell>;
}

function CredentialsPage({ mode, onLogin }: { mode: 'login' | 'register'; onLogin: (user: User) => void }) {
  const navigate = useNavigate();
  const location = useLocation();
  const [pending, setPending] = useState(false);
  const [error, setError] = useState('');
  const creating = mode === 'register';

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const values = new FormData(event.currentTarget);
    const email = String(values.get('email')).trim();
    const password = String(values.get('password'));
    setPending(true);
    setError('');
    try {
      if (creating) {
        await register(email, password);
        navigate('/login', { replace: true, state: { registered: true } });
      } else {
        onLogin(await login(email, password));
        navigate('/dashboard', { replace: true });
      }
    } catch (failure) {
      setError(messageFor(failure));
    } finally {
      setPending(false);
    }
  }

  return <main className="account-card"><div className="sign-in-form">
    <h1>{creating ? 'Create an account' : 'Sign in'}</h1>
    <p>{creating ? 'Set up your secure Folio workspace.' : 'Welcome back. Enter your details to continue.'}</p>
    {!creating && location.state?.registered && <p role="status">Registration submitted. Check your email and verify your address before signing in.</p>}
    <form onSubmit={(event) => void submit(event)}>
      <label htmlFor="email">Email</label>
      <input id="email" name="email" type="email" autoComplete="username" maxLength={254} required />
      <label htmlFor="password">Password</label>
      <input id="password" name="password" type="password" autoComplete={creating ? 'new-password' : 'current-password'}
        minLength={creating ? 12 : undefined} maxLength={72} required />
      {creating && <p className="hint">Use at least 12 characters. The maximum is 72 bytes.</p>}
      {error && <p role="alert">{error}</p>}
      <button disabled={pending}>{pending ? 'Please wait…' : creating ? 'Register' : 'Sign in'}</button>
    </form>
    {!creating && <div className="actions"><Link to="/forgot-password">Forgot password?</Link><Link to="/resend-verification">Resend verification</Link></div>}
    <p><Link to={creating ? '/login' : '/register'}>{creating ? 'Back to sign in' : 'Create an account'}</Link></p>
  </div></main>;
}

function Dashboard({ user, onLogout, onSessionChanged }: { user: User; onLogout: () => void; onSessionChanged: () => void }) {
  const [pending, setPending] = useState(false);
  const [error, setError] = useState('');
  const [expiry, setExpiry] = useState('');

  async function act(action: 'check' | 'logout') {
    setPending(true);
    setError('');
    try {
      if (action === 'logout') {
        await logout();
        onLogout();
      } else {
        const session = await currentSession();
        if (session.userId !== user.id) onSessionChanged();
        else setExpiry(new Date(session.expiresAt).toLocaleString());
      }
    } catch (failure) {
      if (action === 'check' && failure instanceof RequestError && failure.status === 401) onLogout();
      else setError(messageFor(failure));
    } finally {
      setPending(false);
    }
  }

  return <main className="home">
    <h1>Dashboard</h1><section className="profile"><ShieldCheck size={26}/>
    <p>Signed in as {user.email}</p>
    <p>{user.emailVerified ? <span className="role-chip">Email verified</span> : <Link to="/resend-verification">Verify account email to enable password recovery</Link>}</p>
    {expiry && <p role="status">Session expires {expiry}.</p>}
    {error && <p role="alert">{error}</p>}
    <div className="actions">
      <button disabled={pending} onClick={() => void act('check')}>Check session</button>
      <button disabled={pending} onClick={() => void act('logout')}>Sign out</button>
    </div></section>
    <h2>Workspaces</h2><WorkspaceList/>
  </main>;
}

function messageFor(error: unknown): string {
  if (error instanceof RequestError) {
    if (error.status === 400) return 'Check the email and password requirements.';
    if (error.status === 401) return 'Sign-in failed. Check your email and password.';
    if (error.status === 403) return 'The request could not be verified. Please retry.';
    if (error.status === 429) return 'Too many attempts. Wait a moment and try again.';
  }
  return 'The service could not complete your request. Please try again.';
}

const root = document.getElementById('root');
if (!root) throw new Error('Missing application root');
createRoot(root).render(<BrowserRouter><App /></BrowserRouter>);
