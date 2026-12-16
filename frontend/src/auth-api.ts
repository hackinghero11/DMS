const base = '/api/v1/auth';

export type User = { id: string; email: string; emailVerified: boolean };
export type Session = { userId: string; createdAt: string; expiresAt: string };
type Access = { accessToken: string; expiresAt: string };

export class RequestError extends Error {
  constructor(readonly status: number) {
    super(`Request failed (${status})`);
  }
}

let access: Access | null = null;
let refreshInFlight: Promise<Access> | null = null;
let cookieQueue: Promise<unknown> = Promise.resolve();

function cookieOperation<T>(operation: () => Promise<T>): Promise<T> {
  const result = cookieQueue.then(async (): Promise<T> => {
    if (navigator.locks) {
      return await navigator.locks.request('dms-auth-cookie', operation);
    }
    return operation();
  });
  cookieQueue = result.catch(() => undefined);
  return result;
}

async function request(path: string, options?: RequestInit): Promise<Response> {
  const response = await fetch(path, { credentials: 'same-origin', cache: 'no-store', ...options });
  if (!response.ok) {
    throw new RequestError(response.status);
  }
  return response;
}

async function csrfHeader(): Promise<string> {
  const csrf = await request(base + '/csrf');
  const { token } = await csrf.json() as { token: string };
  return token;
}

async function post(path: string, credentials?: Record<string,string>): Promise<Response> {
  try {
    return await postWithCsrf(path, credentials);
  } catch (error) {
    // The security filter rejected the request before the controller could consume a credential.
    if (!(error instanceof RequestError) || error.status !== 403) throw error;
    return postWithCsrf(path, credentials);
  }
}

async function postWithCsrf(path: string, credentials?: Record<string,string>): Promise<Response> {
  const headers = new Headers({ 'X-CSRF-TOKEN': await csrfHeader() });
  if (credentials) headers.set('Content-Type', 'application/json');
  return request(base + path, {
    method: 'POST',
    headers,
    body: credentials ? JSON.stringify(credentials) : undefined,
  });
}

function refreshAccess(): Promise<Access> {
  refreshInFlight ??= cookieOperation(async () => {
    try {
      const response = await post('/refresh');
      access = await response.json() as Access;
      return access;
    } catch (error) {
      if (error instanceof RequestError && error.status === 401) access = null;
      throw error;
    }
  }).finally(() => { refreshInFlight = null; });
  return refreshInFlight;
}

async function withAccess<T>(send: (credential: Access) => Promise<T>): Promise<T> {
  const first = access && Date.parse(access.expiresAt) > Date.now() ? access : await refreshAccess();
  try {
    return await send(first);
  } catch (error) {
    if (!(error instanceof RequestError) || error.status !== 401) throw error;
    const renewed = access && access !== first ? access : await refreshAccess();
    return await send(renewed);
  }
}

export function authorizedRequest<T>(path: string, method = 'GET', body?: object): Promise<T> {
  return withAccess(async credential => {
    const headers = new Headers({ Authorization: `Bearer ${credential.accessToken}` });
    if (body) headers.set('Content-Type', 'application/json');
    const response = await request(path, { method, headers, body: body ? JSON.stringify(body) : undefined });
    return response.status === 204 ? undefined as T : await response.json() as T;
  });
}

export function authorizedDownload(path: string): Promise<Response> {
  return withAccess(credential => request(path, { headers: { Authorization: `Bearer ${credential.accessToken}` } }));
}

export function authorizedUpload(path: string, file: File, onProgress: (percentage: number) => void, key?: string): Promise<void> {
  return withAccess(credential => new Promise<void>((resolve, reject) => {
    const xhr = new XMLHttpRequest();
    xhr.open('POST', path);
    xhr.setRequestHeader('Authorization', `Bearer ${credential.accessToken}`);
    if (key) xhr.setRequestHeader('Idempotency-Key', key);
    xhr.upload.onprogress = event => {
      if (event.lengthComputable) onProgress(Math.round(event.loaded / event.total * 100));
    };
    xhr.onload = () => xhr.status === 201 ? resolve() : reject(new RequestError(xhr.status));
    xhr.onerror = () => reject(new Error('Upload connection interrupted'));
    const form = new FormData();
    form.set('file', file);
    xhr.send(form);
  }));
}

export function forgetAccess() { access = null; }

export function accountLink(path: string, body: Record<string,string>) {
  return cookieOperation(() => post(path, body));
}

export async function register(email: string, password: string): Promise<void> {
  await cookieOperation(() => post('/register', { email, password }));
}

export async function login(email: string, password: string): Promise<User> {
  await cookieOperation(async () => {
    access = await (await post('/login', { email, password })).json() as Access;
  });
  return currentUser();
}

export function currentUser(): Promise<User> {
  return authorizedRequest(base + '/me');
}

export function currentSession(): Promise<Session> {
  return authorizedRequest(base + '/session');
}

export async function logout(): Promise<void> {
  await cookieOperation(async () => {
    await post('/logout');
    access = null;
  });
}
