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
let generation = 0;
const changes = typeof BroadcastChannel === 'function' ? new BroadcastChannel('folio-session') : undefined;
function invalidate() {
  generation++;
  access = null;
  window.dispatchEvent(new Event('folio:end'));
}
changes?.addEventListener('message', invalidate);
function changed() {
  generation++;
  changes?.postMessage('changed');
}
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
  const start = generation;
  refreshInFlight ??= cookieOperation(async () => {
    try {
      if (start !== generation) throw new RequestError(401);
      const response = await post('/refresh');
      const renewed = await response.json() as Access;
      if (start !== generation) throw new RequestError(401);
      access = renewed;
      return access;
    } catch (error) {
      if (start === generation && error instanceof RequestError && error.status === 401) invalidate();
      throw error;
    }
  }).finally(() => { refreshInFlight = null; });
  return refreshInFlight;
}

async function withAccess<T>(send: (credential: Access) => Promise<T>): Promise<T> {
  const start = generation;
  const check = () => { if (generation !== start) throw new RequestError(401); };
  for (let attempt = 0; ; attempt++) {
    check();
    const credential = access && Date.parse(access.expiresAt) > Date.now() ? access : await refreshAccess();
    check();
    try {
      const result = await send(credential);
      check();
      return result;
    } catch (error) {
      if (!(error instanceof RequestError) || error.status !== 401 || generation !== start) throw error;
      if (attempt) { invalidate(); throw error; }
      if (access === credential) access = null;
    }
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

export function changeArchive(path:string,item:{id:string;archivedAt:string},permanent:boolean) {
  return withAccess(credential => {
    const headers = new Headers({Authorization:'Bearer '+credential.accessToken,'X-Archived-At':item.archivedAt});
    if (permanent) headers.set('X-Confirm-Purge',item.id);
    return request(path+'/'+item.id+(permanent?'':'/restore'),{method:permanent?'DELETE':'POST',headers});
  });
}

export function presentLink(signedIn:boolean,download:boolean,body:{token:string;password:string},signal:AbortSignal) {
  const path='/api/v1/shares/'+(download?'content':'inspect');
  const send=(headers:Record<string,string>)=>request(path,{method:'POST',signal,body:JSON.stringify(body),
    headers:{...headers,'Content-Type':'application/json'}});
  if(signedIn) return withAccess(credential=>send({Authorization:'Bearer '+credential.accessToken}));
  return cookieOperation(async()=>send({'X-CSRF-TOKEN':await csrfHeader()}));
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

export function forgetAccess() { access = null; changed(); }

export function accountLink(path: string, body: Record<string,string>) {
  return cookieOperation(() => post(path, body));
}

export async function register(email: string, password: string): Promise<void> {
  await cookieOperation(() => post('/register', { email, password }));
}

export async function login(email: string, password: string): Promise<User> {
  await cookieOperation(async () => {
    access = await (await post('/login', { email, password })).json() as Access;
    changed();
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
    forgetAccess();
  });
}
