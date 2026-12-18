import { useEffect, useState } from 'react';
import type { FormEvent } from 'react';
import { Link } from 'react-router-dom';
import { accountLink, forgetAccess, RequestError } from './auth-api';

const actions = {
  'forgot-password': ['Forgot password', '/password/request', 'Send reset link'],
  'resend-verification': ['Verify your email', '/verification/request', 'Send verification link'],
  'verify-email': ['Confirm your email', '/verification/confirm', 'Verify email'],
  'reset-password': ['Reset your password', '/password/reset', 'Reset password'],
} as const;

export function EmailAction({ mode, onReset }: { mode: keyof typeof actions; onReset: () => void }) {
  const [title, path, button] = actions[mode];
  const request = path.endsWith('/request');
  const reset = mode === 'reset-password';
  const [token, setToken] = useState(() => window.location.hash.slice(1));
  const [busy, setBusy] = useState(false);
  const [done, setDone] = useState(false);
  const [error, setError] = useState('');
  useEffect(() => {
    function readFragment() {
      if (!window.location.hash) return;
      setToken(window.location.hash.slice(1));
      setDone(false);
      setError('');
      history.replaceState(history.state, '', window.location.pathname);
    }
    readFragment();
    window.addEventListener('hashchange', readFragment);
    return () => window.removeEventListener('hashchange', readFragment);
  }, []);

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const data = new FormData(event.currentTarget);
    const password = String(data.get('password') ?? '');
    if (reset && password !== data.get('repeat')) { setError('The two passwords must match.'); return; }
    setBusy(true);
    setError('');
    try {
      await accountLink(path, request ? { email: String(data.get('email')).trim() } : { token, password });
      if (reset) { forgetAccess(); onReset(); }
      setToken('');
      setDone(true);
    } catch (failure) {
      setError(failure instanceof RequestError && failure.status === 429 ? 'Too many attempts. Wait a minute and try again.' :
        request ? 'Could not submit your request. Check the address and try again.' :
        'Could not confirm this link. Check your password or request a fresh link.');
    } finally { setBusy(false); }
  }

  return <main className="account-card"><h1>{title}</h1>
    {!done && <p>{request ? 'Enter your account email to receive a secure link.' : reset ? 'Use at least 12 characters for your new password.' : 'Enter the password you used when you registered.'}</p>}
    {done ? <p role="status">{request ? 'If this address is eligible, a link will arrive in your inbox.' :
      reset ? 'Your password was updated. Sign in again on each device.' : 'Email verified. You can sign in.'}</p> :
      !request && !token ? <p role="alert">Open the complete link from your email.</p> :
      <form key={token} onSubmit={submit}>{request ? <label>Email<input type="email" name="email" autoComplete="email" maxLength={254} required /></label> :
        <><label>{reset ? 'New password' : 'Registration password'}<input name="password" type="password" autoComplete={reset ? 'new-password' : 'current-password'} minLength={12} maxLength={72} required /></label>
        {reset && <label>Confirm new password<input name="repeat" type="password" autoComplete="new-password" required /></label>}</>}
        {error && <p role="alert">{error}</p>}<button disabled={busy}>{busy ? 'Submitting…' : button}</button>
      </form>}
    <p><Link to="/login">Back to sign in</Link></p>
  </main>;
}
