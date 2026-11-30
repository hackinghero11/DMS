import { useEffect, useState } from 'react';
import type { FormEvent } from 'react';
import { createRoot } from 'react-dom/client';
import { BrowserRouter, Link, Navigate, Route, Routes, useLocation, useNavigate } from 'react-router-dom';
import { currentSession, currentUser, login, logout, register, RequestError } from './auth-api';
import type { User } from './auth-api';
import { OrganizationForm, OrganizationHome, OrganizationDashboard } from './organizations';
import { DocumentExplorer } from './documents';
import './style.css';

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

  useEffect(() => { void restore(); }, []);

  if (auth.kind === 'loading') return <main><p role="status">Checking your session…</p></main>;
  if (auth.kind === 'unavailable') {
    return <main><h1>Session unavailable</h1><p role="alert">Could not connect to the sign-in service.</p>
      <button onClick={() => void restore()}>Try again</button></main>;
  }

  return <Routes>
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
    <Route path="/organizations/:org/files" element={auth.kind === 'active' ? <DocumentExplorer /> : <Navigate to="/login" replace />} />
    <Route path="*" element={<Navigate to={auth.kind === 'active' ? '/dashboard' : '/login'} replace />} />
  </Routes>;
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

  return <main>
    <h1>{creating ? 'Create an account' : 'Sign in'}</h1>
    {!creating && location.state?.registered && <p role="status">Registration submitted. Sign in to continue.</p>}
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
    <p><Link to={creating ? '/login' : '/register'}>{creating ? 'Back to sign in' : 'Create an account'}</Link></p>
  </main>;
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

  return <main>
    <h1>Dashboard</h1>
    <p>Signed in as {user.email}</p>
    <p><Link to="/organizations">Organizations</Link></p>
    {expiry && <p role="status">Session expires {expiry}.</p>}
    {error && <p role="alert">{error}</p>}
    <div className="actions">
      <button disabled={pending} onClick={() => void act('check')}>Check session</button>
      <button disabled={pending} onClick={() => void act('logout')}>Sign out</button>
    </div>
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
