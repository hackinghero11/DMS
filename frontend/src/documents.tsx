import { useEffect, useRef, useState } from 'react';
import type { FormEvent, ReactNode } from 'react';
import { Link, useParams, useSearchParams } from 'react-router-dom';
import { authorizedDownload, authorizedRequest, authorizedUpload, RequestError } from './auth-api';

type Permission = 'READ' | 'WRITE' | 'DELETE' | 'SHARE' | 'MANAGE_PERMISSIONS' | 'EDIT';
type Access = { owned: boolean; permissions: Permission[] };
type Folder = Access & { id: string; parentId: string | null; name: string };
type FileItem = Access & { id: string; folderId: string | null; filename: string; originalFilename: string;
  contentType: string; sizeBytes: number; sha256: string; createdAt: string; modifiedAt: string; status: string };
type Page<T> = { items: T[]; nextOffset: number | null };
type Target = Access & { id: string; name: string; kind: 'documents' | 'folders'; parentId?: string | null };
type Edit = { action: 'rename' | 'move' | 'metadata' | 'versions' | 'sharing'; target: Target };
const size = 25;

function message(error: unknown) {
  if (error instanceof RequestError) {
    if (error.status === 404) return 'This file or folder is unavailable.';
    if (error.status === 409) return 'The folder is not empty, the name is in use, or the destination is invalid.';
    if (error.status === 413) return 'The file exceeds the upload limit.';
    if (error.status === 415) return 'The file type does not match a supported extension.';
    if (error.status === 400) return 'Check the file or folder name and try again.';
    if (error.status === 401) return 'Your session expired. Sign in again.';
    if (error.status === 503) return 'Storage is temporarily unavailable. Try again later.';
  }
  return 'The request could not be completed.';
}

function locationQuery(folder: string | null) {
  return folder ? '?folder=' + encodeURIComponent(folder) : '';
}

function useResource<T>(path: string, revision = 0): { data?: T; error?: string } {
  const [state, setState] = useState<{ path: string; revision: number; data?: T; error?: string }>();
  useEffect(() => {
    let cancelled = false;
    authorizedRequest<T>(path).then(
      data => { if (!cancelled) setState({ path, revision, data }); },
      error => { if (!cancelled) setState({ path, revision, error: message(error) }); },
    );
    return () => { cancelled = true; };
  }, [path, revision]);
  return state?.path === path && state.revision === revision ? state : {};
}

function Pager<T>({ path, revision, children }: {
  path: string; revision: number; children: (items: T[]) => ReactNode;
}) {
  const [offset, setOffset] = useState(0);
  const { data, error } = useResource<Page<T>>(path + (path.includes('?') ? '&' : '?') +
    'limit=' + size + '&offset=' + offset, revision);
  if (error) return <p role="alert">{error}</p>;
  if (!data) return <p role="status">Loading…</p>;
  return <>
    {data.items.length > 0 ? children(data.items) : <p>No results.</p>}
    {(offset > 0 || data.nextOffset !== null) && <div className="actions">
      <button type="button" disabled={offset === 0} onClick={() => setOffset(Math.max(0, offset - size))}>Previous</button>
      <button type="button" disabled={data.nextOffset === null} onClick={() => setOffset(data.nextOffset ?? offset)}>Next</button>
    </div>}
  </>;
}

export function DocumentExplorer() {
  const { org = '' } = useParams();
  const [params] = useSearchParams();
  const shared = params.get('shared') === 'true';
  return <Explorer key={org + shared + params.get('folder')} org={org} shared={shared} />;
}

function Explorer({ org, shared }: { org: string; shared: boolean }) {
  const base = '/api/v1/organizations/' + encodeURIComponent(org);
  const [params, setParams] = useSearchParams();
  const folder = params.get('folder');
  const [queryText, setQueryText] = useState('');
  const [search, setSearch] = useState('');
  const [sort, setSort] = useState('NAME');
  const [revision, setRevision] = useState(0);
  const [edit, setEdit] = useState<Edit>();
  const [pending, setPending] = useState(false);
  const [progress, setProgress] = useState<number>();
  const [status, setStatus] = useState('');
  const [error, setError] = useState('');
  const { data: crumbs, error: breadcrumbError } = useResource<Folder[]>(base + '/folders/breadcrumbs' + locationQuery(folder), revision);
  const list = new URLSearchParams({ sort });
  const folders = new URLSearchParams();
  if (folder) folders.set('folder', folder);
  if (shared) { list.set('shared', 'true'); folders.set('shared', 'true'); }
  const folderPath = base + '/folders' + (folders.size ? '?' + folders : '');
  const canCreate = folder ? crumbs?.some(c => c.id === folder && c.permissions.includes('WRITE')) : !shared;
  if (search) list.set('q', search);
  else if (folder) list.set('folder', folder);
  const documentPath = base + '/documents?' + list;
  const targetPath = (target: Target) => base + '/' + target.kind + '/' + target.id;

  function navigate(next: string | null) {
    setParams({ ...(shared && { shared: 'true' }), ...(next && { folder: next }) });
    setEdit(undefined);
    setSearch('');
    setQueryText('');
    setError('');
  }

  async function change(operation: () => Promise<unknown>, success: string, refresh = true) {
    setPending(true);
    setError('');
    setStatus('');
    try {
      await operation();
      setStatus(success);
      if (refresh) {
        setRevision(value => value + 1);
        setEdit(undefined);
      }
    } catch (failure) {
      if (!(failure instanceof DOMException && failure.name === 'AbortError')) setError(message(failure));
    } finally {
      setPending(false);
      setProgress(undefined);
    }
  }

  function create(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = event.currentTarget;
    const name = String(new FormData(form).get('name')).trim();
    void change(async () => {
      await authorizedRequest(base + '/folders', 'POST', { name, parentId: folder });
      form.reset();
    }, 'Folder created.');
  }

  function upload(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const form = event.currentTarget;
    const file = new FormData(form).get('file');
    if (!(file instanceof File) || !file.name) return;
    setProgress(0);
    void change(async () => {
      await authorizedUpload(base + '/documents' + locationQuery(folder), file, setProgress);
      form.reset();
    }, 'Upload complete.');
  }

  function actions(target: Target) {
    const { owned, permissions } = target;
    const canRename = permissions.includes('WRITE') && (target.kind === 'documents' || owned || !!target.parentId);
    const archive = target.kind === 'documents';
    return <div className="actions">
      {target.kind === 'documents' && <>
        <button disabled={pending} onClick={() => void change(() => saveFile(targetPath(target) + '/content', target.name),
          'Download requested.', false)}>Download</button>
        <button disabled={pending} onClick={() => setEdit({ action: 'metadata', target })}>Metadata</button>
        <button disabled={pending} onClick={() => setEdit({ action: 'versions', target })}>Version history</button>
      </>}
      {(permissions.includes('SHARE') || permissions.includes('MANAGE_PERMISSIONS')) &&
        <button disabled={pending} onClick={() => setEdit({ action: 'sharing', target })}>Share</button>}
      {canRename && <button disabled={pending} onClick={() => setEdit({ action: 'rename', target })}>Rename</button>}
      {owned && <button disabled={pending} onClick={() => setEdit({ action: 'move', target })}>Move</button>}
      {permissions.includes('DELETE') && <button disabled={pending} onClick={() => {
        if (window.confirm((archive ? 'Archive ' : 'Delete ') + target.name + '?')) void change(() => authorizedRequest(targetPath(target), 'DELETE'), archive ? 'Archived.' : 'Deleted.');
      }}>{archive ? 'Archive' : 'Delete'}</button>}
    </div>;
  }

  return <main className="org-page">
    <p><Link to={'/organizations/' + org}>Organization dashboard</Link></p>
    <nav className="file-tabs" aria-label="File views">
      <Link to="." aria-current={!shared ? 'page' : undefined}>My files</Link>
      <Link to="?shared=true" aria-current={shared ? 'page' : undefined}>Shared with me</Link>
    </nav>
    <h1>{shared ? 'Shared with me' : 'My files'}</h1>
    <nav className="actions" aria-label="Folder breadcrumbs">
      <button type="button" disabled={pending} onClick={() => navigate(null)}>Root</button>
      {crumbs?.map(crumb => <button type="button" key={crumb.id} disabled={pending}
        aria-current={crumb.id === folder ? 'location' : undefined} onClick={() => navigate(crumb.id)}>{crumb.name}</button>)}
    </nav>
    {breadcrumbError && <p role="alert">{breadcrumbError}</p>}
    <div className="explorer-toolbar"><form className="org-inline" onSubmit={event => { event.preventDefault(); setSearch(queryText.trim()); }}>
      <label>Search filenames<input value={queryText} maxLength={200} onChange={event => setQueryText(event.target.value)} /></label>
      <button disabled={pending}>Search</button>
      {search && <button type="button" onClick={() => { setSearch(''); setQueryText(''); }}>Clear search</button>}
    </form>
    <label>Sort documents<select value={sort} onChange={event => setSort(event.target.value)}>
      <option value="NAME">Filename</option><option value="NEWEST">Newest first</option>
      <option value="OLDEST">Oldest first</option><option value="SIZE">Largest first</option>
    </select></label></div>
    {crumbs && canCreate && <>
    {folder && !crumbs.at(-1)?.owned && <p>New items belong to the folder owner and inherit this folder’s access.</p>}
    <div className="explorer-create">
      {(!folder || crumbs.at(-1)?.owned) && <form className="org-inline" onSubmit={create}>
        <label>New folder name<input name="name" maxLength={200} required /></label>
        <button disabled={pending}>Create folder</button>
      </form>}
      <form className="org-inline" onSubmit={upload}>
        <label>Choose a file<input name="file" type="file" accept=".pdf,.png,.jpg,.jpeg,.txt" required /></label>
        <button disabled={pending}>Upload</button>
      </form>
    </div></>}
    {progress !== undefined && <p role="status">
      <progress value={progress} max={100} aria-label="Upload progress" /> {progress === 100 ? 'Validating and storing…' : progress + '% uploaded'}
    </p>}
    {status && <p role="status">{status}</p>}
    {error && <p role="alert">{error}</p>}
    {edit?.action === 'sharing' && <Sharing base={base} org={org} path={targetPath(edit.target)} target={edit.target}
      close={() => { setEdit(undefined); setRevision(n => n + 1); }} />}
    {edit && edit.action !== 'sharing' && <section aria-label="File or folder action" key={edit.action + edit.target.id}>
      <h2>{edit.action === 'versions' ? 'Version history' : edit.action === 'metadata' ? 'Document metadata' : (edit.action === 'move' ? 'Move ' : 'Rename ') + edit.target.name}</h2>
      <button type="button" disabled={pending} onClick={() => setEdit(undefined)}>Close action</button>
      {edit.action === 'rename' && <form className="org-inline" onSubmit={event => {
        event.preventDefault();
        const name = String(new FormData(event.currentTarget).get('name')).trim();
        void change(() => authorizedRequest(targetPath(edit.target) + '/name', 'PUT', { name }), 'Renamed.');
      }}>
        <label>New name<input name="name" defaultValue={edit.target.name} maxLength={200} required /></label>
        <button disabled={pending}>Save name</button>
      </form>}
      {edit.action === 'move' && <Destination base={base} target={edit.target} pending={pending} onMove={destination =>
        void change(() => authorizedRequest(targetPath(edit.target) + (edit.target.kind === 'folders' ? '/parent' : '/folder'),
          'PUT', { folderId: destination }), 'Moved.')} />}
      {edit.action === 'versions' && <History path={targetPath(edit.target)} editable={edit.target.permissions.some(p => p === 'WRITE' || p === 'EDIT')} revision={revision} refresh={() => setRevision(n => n+1)} />}
      {edit.action === 'metadata' && <Metadata path={targetPath(edit.target)} />}
    </section>}
    {!search && <section aria-label="Folders">
      <h2>Folders</h2>
      <Pager<Folder> key={folderPath} path={folderPath} revision={revision}>{folders =>
        <ul className="org-list">{folders.map(item => <li key={item.id}>
          <button type="button" disabled={pending} onClick={() => navigate(item.id)}>Open {item.name}</button>
          <AccessLabel access={item} />
          {actions({ ...item, kind: 'folders' })}
        </li>)}</ul>}
      </Pager>
    </section>}
    <section aria-label="Documents">
      <h2>{search ? 'Filename search results' : 'Documents'}</h2>
      <Pager<FileItem> key={documentPath} path={documentPath} revision={revision}>{files =>
        <ul className="org-list">{files.map(file => <li key={file.id}>
          <strong>{file.filename}</strong> · {file.sizeBytes.toLocaleString()} bytes
          <AccessLabel access={file} />
          {actions({ ...file, name: file.filename, kind: 'documents' })}
        </li>)}</ul>}
      </Pager>
    </section>
  </main>;
}

type Version = { id: string; versionNumber: number; filename: string; sizeBytes: number; createdAt: string };
function History({ path, editable, revision, refresh }: { path: string; editable: boolean; revision: number; refresh: () => void }) {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [selection, setSelection] = useState<{file: File; key: string}>();
  const [progress, setProgress] = useState(0);
  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    if (!selection) return;
    const form = event.currentTarget;
    setBusy(true); setError(''); setProgress(0);
    try {
      await authorizedUpload(path + '/versions', selection.file, setProgress, selection.key);
      form.reset(); setSelection(undefined); refresh();
    } catch (failure) { setError(message(failure)); } finally { setBusy(false); }
  }
  return <>{editable && <form onSubmit={submit} className="org-inline">
    <label>New version file<input type="file" required accept=".txt,.pdf,.png,.jpg,.jpeg" disabled={busy} onChange={event => {
      const file=event.target.files?.[0]; setSelection(file ? { file, key: crypto.randomUUID() } : undefined);
    }} /></label><button disabled={busy || !selection}>Upload version</button>
    {busy && <progress aria-label="Version upload progress" max={100} value={progress} />}
  </form>}
    {error && <p role="alert">{error}</p>}
    <Pager<Version> path={path+'/versions'} revision={revision}>{versions => <ol className="org-list">{versions.map(v =>
      <li key={v.id}><strong>Version {v.versionNumber}</strong> · {v.filename} · {new Date(v.createdAt).toLocaleString()}
        <button onClick={() => void saveFile(path+'/versions/'+v.id+'/content',v.filename).catch(err => {
          if (err?.name !== 'AbortError') setError(message(err));
        })}>Download version {v.versionNumber}</button></li>)}</ol>}</Pager>
  </>;
}

function AccessLabel({ access }: { access: Access }) {
  return <span className="role-chip">{access.owned ? 'Owned by you' : access.permissions.join(' · ')}</span>;
}

type Audience = 'USER' | 'DEPARTMENT' | 'TEAM' | 'ORGANIZATION';
type Recipient = { subjectType: Audience; subjectId: string; label: string };
type Assignment = Recipient & { editable: boolean; delegated: boolean; permissions: Permission[] };
type DirectoryEntry = { id: string; name: string };

function RecipientPicker({ base, org, owner, select }: {
  base: string; org: string; owner: boolean; select: (recipient: Recipient) => void;
}) {
  const { data: me } = useResource<{ id: string }>('/api/v1/auth/me');
  const [type, setType] = useState<Audience>('USER');
  const [department, setDepartment] = useState<DirectoryEntry>();
  const directory = base + '/departments' + (department ? '/' + department.id + '/teams' : '');
  return <>
    {owner && <label>Share with <select value={type} onChange={event => {
      setType(event.target.value as Audience); setDepartment(undefined);
    }}>
      <option value="USER">Individual</option><option value="DEPARTMENT">Department</option>
      <option value="TEAM">Team</option><option value="ORGANIZATION">Entire organization</option>
    </select></label>}
    {type === 'USER' && me && <Pager<{ userId: string; email: string }> path={base + '/members'} revision={0}>{rows =>
      <div className="recipient-list">{rows.filter(m => m.userId !== me.id).map(m =>
        <button key={m.userId} onClick={() => select({ subjectType: type, subjectId: m.userId, label: m.email })}>{m.email}</button>)}
        {rows.every(m => m.userId === me.id) && <p>No other members on this page.</p>}
      </div>}</Pager>}
    {type === 'ORGANIZATION' && <p><button onClick={() => select({
      subjectType: type, subjectId: org, label: 'All current and future members'
    })}>All current and future members</button></p>}
    {(type === 'TEAM' || type === 'DEPARTMENT') && <>
      {type === 'TEAM' && <p>{department
        ? <button onClick={() => setDepartment(undefined)}>Change department · {department.name}</button>
        : 'Choose a department to see its teams.'}</p>}
      <Pager<DirectoryEntry> key={directory} path={directory} revision={0}>{entries =>
        <div className="recipient-list">{entries.map(entry =>
          <button key={entry.id} onClick={() => type === 'TEAM' && !department ? setDepartment(entry) :
            select({ subjectType: type, subjectId: entry.id, label: entry.name })}>{entry.name}</button>)}</div>}</Pager>
    </>}
  </>;
}

const descriptions: Record<Permission, string> = {
  READ: 'Read and download all versions',
  WRITE: 'Rename and add content',
  DELETE: 'Archive files and delete empty folders',
  SHARE: 'Share read access with individuals',
  MANAGE_PERMISSIONS: 'Delegate selected data permissions to individuals',
  EDIT: 'Add versions only (legacy)'
};

function Sharing({ base, org, path, target, close }: {
  base: string; org: string; path: string; target: Target; close: () => void;
}) {
  const dialog = useRef<HTMLDialogElement>(null);
  useEffect(() => {
    const element = dialog.current!;
    element.showModal();
    return () => element.close();
  }, []);
  const [revision, setRevision] = useState(0);
  const [offset, setOffset] = useState(0);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const [recipient, setRecipient] = useState<Recipient>();
  const [rights, setRights] = useState<Permission[]>(['READ']);
  const endpoint = path + '/permissions';
  const { data, error: loadError } = useResource<Page<Assignment> & { delegable: Permission[] }>(
    endpoint + '?offset=' + offset + '&limit=' + size, revision);
  function pick(next?: Recipient, initial: Permission[] = ['READ']) {
    setRecipient(next); setRights(initial); setError('');
  }
  async function change(subject: Recipient, permissions?: Permission[]) {
    setBusy(true); setError('');
    try {
      await authorizedRequest(endpoint + '/' + subject.subjectType + '/' + subject.subjectId,
        permissions ? 'PUT' : 'DELETE', permissions ? { permissions } : undefined);
      setOffset(0); setRevision(n => n + 1); pick();
    } catch (failure) {
      setError(failure instanceof RequestError && [400,404].includes(failure.status)
        ? 'Access could not be changed. Check the recipient and your sharing rights.' : message(failure));
    } finally { setBusy(false); }
  }
  return <dialog className="sharing" ref={dialog} aria-labelledby="share-title" onCancel={event => {
    event.preventDefault(); if (!busy) close();
  }}>
    <div className="share-header"><h2 id="share-title">Share {target.name}</h2>
      <button disabled={busy} onClick={close}>Close</button></div>
    <p>{target.kind === 'folders' ? 'Read, write and delete apply to all current and future contents. Sharing authority stays here.'
      : 'Recipients can read the entire version history.'} Removing a direct grant preserves access from other sources.</p>
    {(error || loadError) && <p role="alert">{error || loadError}</p>}
    {!data && !loadError && <p role="status">Loading permissions…</p>}
    {data && (recipient ? <>
      <h3>{recipient.label}</h3>
      <fieldset disabled={busy}><legend>Permissions</legend>
        {data.delegable.filter(p => recipient.subjectType === 'USER' || !['SHARE','MANAGE_PERMISSIONS'].includes(p))
          .map(p => <label key={p}><input type="checkbox" checked={rights.includes(p)} disabled={p === 'READ'}
            onChange={e => setRights(e.target.checked ? [...rights.filter(r => r !== 'EDIT'), p] : rights.filter(r => r !== p))} />
            {descriptions[p]}</label>)}
        {rights.includes('EDIT') && <label><input type="checkbox" checked onChange={() => setRights(['READ'])} />{descriptions.EDIT}</label>}
      </fieldset>
      <p>Saving replaces this recipient’s direct permissions. Changing a delegate’s permissions removes their delegated shares here.</p>
      <div className="actions"><button disabled={busy} onClick={() => void change(recipient, rights)}>Save permissions</button>
        <button disabled={busy} onClick={() => pick()}>Cancel</button></div>
    </> : <>
      <h3>Direct access</h3>
      {!data.items.length && <p>No direct assignments on this page.</p>}
      <ul className="org-list">{data.items.map(g => <li key={g.subjectType + g.subjectId}>
        <strong>{g.label} · {g.permissions.join(', ')}</strong> <small>{g.subjectType}{g.delegated && ' · Delegated'}</small>
        {g.editable && <div className="actions">
          <button disabled={busy} onClick={() => pick(g, g.permissions)}>Edit permissions</button>
          <button disabled={busy} onClick={() => void change(g)}>Revoke access</button>
        </div>}</li>)}</ul>
      <div className="actions">
        {offset > 0 && <button disabled={busy} onClick={() => setOffset(offset - size)}>Previous grants</button>}
        {data.nextOffset !== null && <button disabled={busy} onClick={() => setOffset(data.nextOffset!)}>Next grants</button>}
      </div>
      <h3>Add or replace a grant</h3>
      <RecipientPicker base={base} org={org} owner={target.owned} select={pick} />
    </>)}
  </dialog>;
}

function Destination({ base, target, pending, onMove }: {
  base: string; target: Target; pending: boolean; onMove: (folder: string | null) => void;
}) {
  const [folder, setFolder] = useState<string | null>(null);
  const { data: crumbs, error } = useResource<Folder[]>(base + '/folders/breadcrumbs' + locationQuery(folder));
  return <>
    <nav aria-label="Destination folders" className="actions">
      <button onClick={() => setFolder(null)} disabled={pending}>Destination root</button>
      {crumbs?.map(crumb => <button key={crumb.id} disabled={pending} onClick={() => setFolder(crumb.id)}>{crumb.name}</button>)}
    </nav>
    {error && <p role="alert">{error}</p>}
    <p>Moving changes inherited access. Direct shares stay with the item.</p>
    <button disabled={pending || !crumbs} onClick={() => onMove(folder)}>Move here</button>
    <Pager<Folder> key={folder} path={base + '/folders' + locationQuery(folder)} revision={0}>{folders =>
      <ul>{folders.filter(item => item.owned && (target.kind !== 'folders' || item.id !== target.id)).map(item => <li key={item.id}>
        <button disabled={pending} onClick={() => setFolder(item.id)}>Select {item.name}</button>
      </li>)}</ul>}
    </Pager>
  </>;
}

function Metadata({ path }: { path: string }) {
  const { data, error } = useResource<FileItem>(path);
  if (error) return <p role="alert">{error}</p>;
  if (!data) return <p role="status">Loading metadata…</p>;
  return <dl>
    <dt>Filename</dt><dd>{data.filename}</dd>
    <dt>Original filename</dt><dd>{data.originalFilename}</dd>
    <dt>Content type</dt><dd>{data.contentType}</dd>
    <dt>Size</dt><dd>{data.sizeBytes} bytes</dd>
    <dt>SHA-256</dt><dd><code style={{ overflowWrap: 'anywhere' }}>{data.sha256}</code></dd>
    <dt>Created</dt><dd>{new Date(data.createdAt).toLocaleString()}</dd>
    <dt>Modified</dt><dd>{new Date(data.modifiedAt).toLocaleString()}</dd>
    <dt>Status</dt><dd>{data.status}</dd>
  </dl>;
}

type SaveHandle = { createWritable(): Promise<WritableStream<Uint8Array>> };
type SaveWindow = Window & { showSaveFilePicker?: (options: { suggestedName: string }) => Promise<SaveHandle> };

async function saveFile(path: string, name: string) {
  const picker = (window as SaveWindow).showSaveFilePicker;
  const destination = picker ? await picker.call(window, { suggestedName: name }) : null;
  const response = await authorizedDownload(path);
  if (destination && response.body) {
    const writable = await destination.createWritable();
    await response.body.pipeTo(writable);
    return;
  }
  const url = URL.createObjectURL(await response.blob());
  const link = document.createElement('a');
  link.href = url;
  link.download = name;
  link.click();
  window.setTimeout(() => URL.revokeObjectURL(url), 10_000);
}
