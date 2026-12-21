import { useEffect, useRef, useState } from 'react';
import type { FormEvent, ReactNode } from 'react';
import { LinkManager } from './lifecycle';
import { Advanced, Governance, type Classification, type FilterValues } from './governance';
import { Modal, useWorkspace, preference, remember } from './workspace';
import { Archive, ArrowDownAZ, ChevronRight, Download, Ellipsis, Files, FileText, FolderInput, FolderOpen,
  SlidersHorizontal, FolderPlus, History as HistoryIcon, Image as ImageIcon, Info, LayoutGrid, List, Pencil, Trash2, Upload, UserPlus, Users, X } from 'lucide-react';
import { useParams, useSearchParams } from 'react-router-dom';
import { authorizedDownload, authorizedRequest, authorizedUpload, RequestError } from './auth-api';

type Permission = 'READ' | 'WRITE' | 'DELETE' | 'SHARE' | 'MANAGE_PERMISSIONS' | 'EDIT';
type Access = { allowDownload?:boolean; owned: boolean; permissions: Permission[] };
type Folder = Access & { id: string; parentId: string | null; name: string };
type FileItem = Access & { classification: Classification; tags:string[]; id: string; folderId: string | null; filename: string; originalFilename: string;
  contentType: string; sizeBytes: number; sha256: string; createdAt: string; modifiedAt: string; status: string };
type Page<T> = { items: T[]; nextOffset: number | null };
type Target = Access & { id: string; name: string; kind: 'documents' | 'folders'; classification?:Classification; modifiedAt?:string; parentId?: string | null };
type Edit = { action: 'rename' | 'move' | 'metadata' | 'versions' | 'sharing'; target: Target };
const size = 25;

function message(error: unknown) {
  if (error instanceof RequestError) {
    if (error.status === 404) return 'This file or folder is unavailable.';
    if (error.status === 429) return 'Request limit reached. Wait a minute before trying again.';
    if (error.status === 422) return 'Upload blocked by security policy. The file was not published.';
    if (error.status === 409) return 'Check the name, folder contents, destination and sharing policy.';
    if (error.status === 507) return 'Organization storage quota reached. Ask your administrator to increase capacity or permanently remove unneeded files.';
    if (error.status === 413) return 'The file exceeds the upload limit.';
    if (error.status === 415) return 'The file type does not match a supported extension.';
    if (error.status === 400) return 'Check names, filter values and date ranges and try again.';
    if (error.status === 401) return 'Your session expired. Sign in again.';
    if (error.status === 503) return 'Storage or security checks are temporarily unavailable. Try again later.';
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
  if (!data) return <div className="skeleton" role="status" aria-label="Loading"/>;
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
  const { query } = useWorkspace();
  const [filters, apply] = useState<FilterValues>({});
  return <Explorer key={org + params.toString() + query + JSON.stringify(filters)} org={org} shared={params.get('shared') === 'true'}
    filters={filters} apply={apply} />;
}

function bytes(n: number) {
  if (n < 1024) return n + ' B';
  return n < 1048576 ? (n / 1024).toFixed(1) + ' KB' : (n / 1048576).toFixed(1) + ' MB';
}

function StorageNote({base, revision}: {base: string; revision: number}) {
  const {data, error} = useResource<{ownedBytes: number; maxUploadBytes: number}>(base + '/storage', revision);
  if (error) return <small className="storage-note" role="status">Storage usage unavailable.</small>;
  if (!data) return null;
  return <small className="storage-note">Your files use {bytes(data.ownedBytes)} including versions and trash. Limit {bytes(data.maxUploadBytes)} per upload.</small>;
}

function FileMark({file}: {file: FileItem}) {
  const type = file.filename.split('.').at(-1)?.toUpperCase();
  const Icon = file.contentType.startsWith('image/') ? ImageIcon : FileText;
  return <span className="sheet" aria-hidden="true"><Icon/><b>{type}</b></span>;
}

function Actions({ left, top, close, children }: {
  left: number; top: number; close: () => void; children: ReactNode
}) {
  const ref = useRef<HTMLDialogElement>(null);
  useEffect(() => {
    const menu = ref.current!;
    menu.showModal();
    menu.style.left = Math.max(8, Math.min(innerWidth - menu.offsetWidth - 10,left)) + 'px';
    menu.style.top = Math.max(8, Math.min(innerHeight - menu.offsetHeight - 10,top)) + 'px';
    return () => menu.close();
  }, [left, top]);
  return <dialog ref={ref} className="pop context" aria-label="Item actions" onCancel={close}
    onClick={e => { if (e.target === ref.current || (e.target as Element).closest('button')) close(); }}
    onKeyDown={e => {
      if (e.key !== 'ArrowDown' && e.key !== 'ArrowUp') return;
      e.preventDefault();
      const buttons = Array.from(e.currentTarget.querySelectorAll('button'));
      buttons[(buttons.indexOf(document.activeElement as HTMLButtonElement) + (e.key === 'ArrowDown' ? 1 : -1) + buttons.length) % buttons.length]?.focus();
    }}>{children}</dialog>;
}

function Explorer({ org, shared, filters, apply }: { org: string; shared: boolean; filters: FilterValues; apply: (filters:FilterValues)=>void }) {
  const [filterDialog, setFilterDialog] = useState(false);
  const filtered = Object.keys(filters).length > 0;
  const base = '/api/v1/organizations/' + encodeURIComponent(org);
  const [params, setParams] = useSearchParams();
  const folder = params.get('folder');
  const { query, notify } = useWorkspace();
  const [sort, setSort] = useState('NAME');
  const [revision, setRevision] = useState(0);
  const [edit, setEdit] = useState<Edit>();
  const [moving, setMoving] = useState(false);
  const [creating, setCreating] = useState(false);
  const [busy, setBusy] = useState(false);
  const [progress, setProgress] = useState<{index: number; count: number; value: number}>();
  const [error, setError] = useState('');
  const [drag, setDrag] = useState(false);
  const [view, setView] = useState(preference('view','grid'));
  const [menu, setMenu] = useState<{target: Target; left: number; top: number}>();
  const [selected, select] = useState<Target[]>([]);
  const [confirm, setConfirm] = useState<Target[]>([]);
  const [fileOffset, pageFiles] = useState(0);
  const [folderOffset, pageFolders] = useState(0);
  const picker = useRef<HTMLInputElement>(null);
  const alive = useRef(true);
  useEffect(() => () => { alive.current = false; }, []);
  const { data: crumbs, error: crumbError } = useResource<Folder[]>(base + '/folders/breadcrumbs' + locationQuery(folder), revision);
  const common = new URLSearchParams({ shared: String(shared), limit: String(size) });
  if (folder && !query && !filtered) common.set('folder', folder);
  const folders = useResource<Page<Folder>>(base + '/folders?' + common + '&offset=' + folderOffset, revision);
  const files = useResource<Page<FileItem>>(base + '/documents?' + common + '&' +
    new URLSearchParams({...filters, sort, q: query, offset: String(fileOffset)}), revision);
  const current = crumbs?.at(-1);
  const canUpload = !filtered && !query && (folder ? current?.permissions.includes('WRITE') : !shared);
  const canCreate = canUpload && (!folder || current?.owned);
  const path = (target: Target) => base + '/' + target.kind + '/' + target.id;
  function navigate(next: string | null) {
    setParams({ ...(shared && { shared: 'true' }), ...(next && { folder: next }) });
  }
  function close() {
    setEdit(undefined); setMoving(false); setCreating(false); setConfirm([]); setError('');
  }
  function reload() {
    select([]); setMenu(undefined); setRevision(r => r + 1);
  }
  async function change(operation: () => Promise<unknown>, success: string, refresh = true) {
    setBusy(true); setError('');
    try {
      await operation();
      if (!alive.current) return;
      notify(success);
      if (refresh) { close(); reload(); }
    } catch (failure) {
      if (failure instanceof RequestError && failure.status === 404) { close(); reload(); }
      if (!(failure instanceof DOMException && failure.name === 'AbortError')) setError(message(failure));
    } finally { setBusy(false); }
  }
  async function batch<T>(items: T[], action: (item: T, i: number) => Promise<unknown>, label: string) {
    if (!items.length || busy) return;
    setBusy(true); close();
    const failures: string[] = [];
    for (const [i, item] of items.entries()) {
      if (!alive.current) return;
      try { await action(item, i); } catch (failure) { failures.push('Item ' + (i+1) + ' · ' + message(failure)); }
    }
    if (!alive.current) return;
    setProgress(undefined); setBusy(false); reload();
    if (failures.length) setError((items.length - failures.length) + ' of ' + items.length + ' completed. ' + failures.slice(0,3).join(' '));
    else notify(label);
  }
  function upload(list: FileList) {
    if (!canUpload) return;
    const queue = Array.from(list);
    void batch(queue, (file,i) => {
      const track = (value: number) => setProgress({index:i+1,count:queue.length,value});
      track(0);
      return authorizedUpload(base + '/documents' + locationQuery(folder), file, track);
    }, 'Upload complete.');
  }
  function more(target: Target, e: React.MouseEvent) {
    e.preventDefault();
    if (busy) return;
    const rect = e.currentTarget.getBoundingClientRect();
    setMenu({target, left:e.clientX || rect.right-190, top:e.clientY || rect.bottom});
  }
  function actions(target: Target) {
    const doc = target.kind === 'documents';
    const {owned, permissions} = target;
    const show = (action: Edit['action']) => { close(); setEdit({action,target}); };
    return <>
      {doc ? <>
        {target.allowDownload!==false && <button onClick={() => void change(() => saveFile(path(target)+'/content',target.name),'Download requested.',false)}><Download/>Download</button>}
        <button onClick={() => show('metadata')}><Info/>Metadata</button>
        <button onClick={() => show('versions')}><HistoryIcon/>Version history</button>
      </> : <button onClick={() => navigate(target.id)}><FolderOpen/>Open</button>}
      {target.classification!=='RESTRICTED' && (permissions.includes('SHARE') || permissions.includes('MANAGE_PERMISSIONS')) &&
        <button onClick={() => show('sharing')}><UserPlus/>Share</button>}
      {permissions.includes('WRITE') && (doc || owned || target.parentId) &&
        <button onClick={() => show('rename')}><Pencil/>Rename</button>}
      {owned && target.classification!=='CONFIDENTIAL' && target.classification!=='RESTRICTED' && <button onClick={() => show('move')}><FolderInput/>Move</button>}
      {permissions.includes('DELETE') && <button className="danger" onClick={() => setConfirm([target])}>
        {doc ? <Archive/> : <Trash2/>}{doc ? 'Archive' : 'Delete'}</button>}
    </>;
  }
  function tile(target: Target, file?: FileItem) {
    const checked = selected.some(item => item.id === target.id && item.kind === target.kind);
    const date = file && new Date(file.modifiedAt).toLocaleDateString(undefined,{month:'short',day:'numeric',year:'numeric'});
    return <li key={target.id} onContextMenu={e => more(target,e)}
      onKeyDown={e => {if (e.key === 'ContextMenu' || (e.shiftKey && e.key === 'F10')) {
        e.preventDefault(); const rect=e.currentTarget.getBoundingClientRect();
        setMenu({target,left:rect.left,top:rect.top});
      }}}
      className={'tile ' + (file ? file.contentType === 'application/pdf' ? 'pdf' : file.contentType.startsWith('image/') ? 'image' : 'text' : 'folder') + (checked ? ' selected' : '')}>
      <input type="checkbox" aria-label={'Select ' + target.name} checked={checked} disabled={busy}
        onChange={() => select(checked ? selected.filter(t => t.id !== target.id || t.kind !== target.kind) : [...selected,target])}/>
      <button className="item" title={target.name} aria-label={(file ? 'Details for ' : 'Open ') + target.name}
        onClick={() => file ? setEdit({action:'metadata',target}) : navigate(target.id)}>
        <span className="visual">{file && file.classification!=='INTERNAL' && <span className="tier">{file.classification}</span>}{file ? <FileMark file={file}/> : <span className="folder-mark"/>}</span>
        <span className="item-name"><strong>{target.name}</strong>
          {file && <small><span>{bytes(file.sizeBytes)}</span><span>{date}</span></small>}</span>
        <span className={'access' + (target.owned ? ' personal' : '')} title={target.permissions.join(', ')}>
          {target.owned ? 'Owner' : <><Users/>{target.permissions.includes('WRITE') ? 'Edit' : 'Shared'}</>}
        </span>
      </button>
      <button className="icon more" aria-label={'Actions for ' + target.name} disabled={busy} onClick={e => more(target,e)}><Ellipsis/></button>
    </li>;
  }
  function pages(offset: number, next: number | null, set: (value:number) => void) {
    if (!offset && next === null) return null;
    return <div className="pagination">
      <button disabled={!offset} onClick={() => {select([]);set(offset-size);}}>Previous</button>
      Page {1+offset/size}
      <button disabled={next===null} onClick={() => {select([]);set(next!);}}>Next</button></div>;
  }
  const title = shared ? 'Shared with me' : 'My files';
  const alert = error && <p role="alert">{error}</p>;
  return <main className={'explorer ' + view + (drag ? ' dragging' : '')}
    onDragOver={e => {e.preventDefault();if(canUpload && !busy) setDrag(true);}}
    onDragLeave={e => {if (!e.currentTarget.contains(e.relatedTarget as Node | null)) setDrag(false);}}
    onDrop={e => {e.preventDefault();setDrag(false);upload(e.dataTransfer.files);}}>
    {drag && <div className="drop"><Upload/>Drop files to upload</div>}
    {folder && !filtered && <nav className="crumbs" aria-label="Folder breadcrumbs">
      <button aria-label="Root" onClick={() => navigate(null)}>{title}</button>
      {crumbs?.map(c => <span key={c.id}><ChevronRight/><button aria-current={c.id === folder ? 'location' : undefined}
        onClick={() => navigate(c.id)}>{c.name}</button></span>)}
    </nav>}
    <div className="heading">
      <h1>{query ? 'Results for “'+query+'”' : filtered ? 'Filtered files' : current?.name || title}</h1>
      <div className="actions">
        <button aria-label="Search filters" onClick={() => setFilterDialog(true)}><SlidersHorizontal/>Filters</button>
        {canCreate && <button onClick={() => { close(); setCreating(true); }} disabled={busy}><FolderPlus/>New folder</button>}
        {canUpload && <><input hidden multiple type="file" ref={picker} aria-label="Choose a file" accept=".pdf,.png,.jpg,.jpeg,.txt"
          onChange={e => { if (e.target.files) upload(e.target.files); e.target.value=''; }}/>
          <button className="primary" disabled={busy} onClick={() => picker.current?.click()}><Upload/>Upload</button></>}
      </div>
    </div>
    {!shared && !folder && !filtered && !query && <StorageNote base={base} revision={revision}/>}
    {filtered && <div className="actions filter-chips">{Object.entries(filters).map(([k,v]) =>
      <button key={k} onClick={() => {const next = {...filters};delete next[k];apply(next);}}>{k} · {v}<X/></button>)}
      <button onClick={() => apply({})}>Clear filters</button></div>}
    {filterDialog && <Modal close={() => setFilterDialog(false)} title="Search filters">
      <Advanced values={filters} apply={next => {setFilterDialog(false); apply(next);}}/>
    </Modal>}
    {current && !current.owned && canUpload && <p>Uploads belong to the folder owner and inherit this folder’s access.</p>}
    {progress && <div role="status">Uploading {progress.index} of {progress.count} <progress aria-label="Upload progress" max={100} value={progress.value}/> {progress.value}%</div>}
    {crumbError && <p role="alert">{crumbError}</p>}
    {!creating && !moving && !edit && alert}
    <div className="tools">
      {selected.length > 0 ? <div className="selection">
        <button className="icon" aria-label="Clear selection" onClick={() => select([])}><X/></button>
        {selected.length} selected
        {selected.every(t => t.owned && t.kind === 'documents' && t.classification!=='CONFIDENTIAL' && t.classification!=='RESTRICTED') &&
          <button disabled={busy} onClick={() => setMoving(true)}><FolderInput/>Move selected</button>}
        {selected.every(t=>t.permissions.includes('DELETE')) && <button disabled={busy} onClick={() => setConfirm(selected)}><Trash2/>Remove selected</button>}
      </div> : <label className="select-page"><input type="checkbox" checked={false}
        disabled={busy || !files.data?.items.length} onChange={() => select((files.data?.items ?? []).map(f =>
          ({...f,kind:'documents',name:f.filename})))}/>Select files on page</label>}
      <div className="actions">
        <label className="sort"><ArrowDownAZ/><select aria-label="Sort documents" value={sort} onChange={e => {
          select([]); pageFiles(0); setSort(e.target.value);
        }}>
          <option value="NAME">Name</option><option value="NEWEST">Newest</option>
          <option value="OLDEST">Oldest</option><option value="SIZE">Largest</option>
        </select></label>
        <div className="toggle">{['grid','list'].map(v => <button className="icon" key={v} aria-label={v+' view'} aria-pressed={view===v}
          onClick={() => {setView(v);remember('view',v);}}>{v==='grid'?<LayoutGrid/>:<List/>}</button>)}</div>
      </div>
    </div>
    {!query && !filtered && <section aria-label="Folders"><h2>Folders</h2>
      {folders.error ? <p role="alert">{folders.error}</p> : !folders.data ? <div className="skeleton" role="status" aria-label="Loading folders"/> :
        <>{folders.data.items.length ? <ul className="tiles folders">{folders.data.items.map(f => tile({...f,kind:'folders'}))}</ul>
          : <div className="empty-line"><FolderOpen/>No folders here</div>}
          {pages(folderOffset,folders.data.nextOffset,pageFolders)}</>}
    </section>}
    <section aria-label="Documents"><h2>Files</h2>
      {files.error ? <p role="alert">{files.error}</p> : !files.data ? <div className="skeleton" role="status" aria-label="Loading files"/> :
        <>{files.data.items.length ? <ul className="tiles documents">{files.data.items.map(f => tile({...f,name:f.filename,kind:'documents'},f))}</ul>
          : <div className="empty"><Files/><strong>{query?'No matching files':shared?'No files shared here':'No files here yet'}</strong>
            {canUpload && <span>Drop files here or choose Upload above.</span>}</div>}
          {pages(fileOffset,files.data.nextOffset,pageFiles)}</>}
    </section>
    {menu && <Actions left={menu.left} top={menu.top} close={() => setMenu(undefined)}>{actions(menu.target)}</Actions>}
    {moving && <Modal title={'Move ' + selected.length + ' files'} close={close}>
      <Destination base={base} target={selected[0]} pending={busy} onMove={folderId =>
        void batch(selected, t => authorizedRequest(path(t) + '/folder', 'PUT', {folderId}), 'Files moved.')}/>
    </Modal>}
    {!!confirm.length && <Modal title="Remove items?" close={close}>
      <p>{confirm.length===1 ? confirm[0].name : confirm.length+' selected items'}</p>
      <p>Files move to the owner's recycle bin with all versions. Direct shares and links are revoked. Only empty folders can be deleted. Each change is applied separately.</p>
      {confirm.length > 1 && <ul className="review">{confirm.map(t => <li key={t.kind+t.id}>{t.name}</li>)}</ul>}
      <button className="destructive" onClick={() => void batch(confirm,t => authorizedRequest(path(t),'DELETE'),'Items removed.')}>Confirm removal</button>
    </Modal>}
    {creating && <Modal title="New folder" close={close} busy={busy}>
      <form onSubmit={event => {
        event.preventDefault();
        const name=String(new FormData(event.currentTarget).get('name')).trim();
        void change(() => authorizedRequest(base+'/folders','POST',{name,parentId:folder}),'Folder created.');
      }}><label>New folder name<input autoFocus name="name" maxLength={200} required/></label>{alert}
      <button disabled={busy} className="primary">Create folder</button></form>
    </Modal>}
    {edit?.action === 'sharing' && <Sharing base={base} org={org} path={path(edit.target)} target={edit.target}
      close={() => { close(); reload(); }} />}
    {edit && edit.action !== 'sharing' && <Modal close={close} busy={busy} panel={['versions','metadata'].includes(edit.action)}
      title={edit.action === 'versions' ? 'Version history' : edit.action === 'metadata' ? 'Document metadata' : (edit.action === 'move' ? 'Move ' : 'Rename ') + edit.target.name}>
      {alert}
      {edit.action === 'rename' && <form onSubmit={event => {
        event.preventDefault();
        const name = String(new FormData(event.currentTarget).get('name')).trim();
        void change(() => authorizedRequest(path(edit.target) + '/name', 'PUT', { name }), 'Renamed.');
      }}>
        <label>New name<input name="name" defaultValue={edit.target.name} maxLength={200} required /></label>
        <button className="primary" disabled={busy}>Save name</button>
      </form>}
      {edit.action === 'move' && <Destination base={base} target={edit.target} pending={busy} onMove={destination =>
        void change(() => authorizedRequest(path(edit.target) + (edit.target.kind === 'folders' ? '/parent' : '/folder'),
          'PUT', { folderId: destination }), 'Moved.')} />}
      {edit.action === 'versions' && <History path={path(edit.target)} download={edit.target.allowDownload!==false} editable={edit.target.permissions.some(p => p === 'WRITE' || p === 'EDIT')} revision={revision} refresh={text => {reload(); notify(text);}} />}
      {edit.action === 'metadata' && <Metadata path={path(edit.target)} saved={() => {close();reload();notify('Classification and tags saved.');}} />}
    </Modal>}
  </main>;
}

type Version = { sha256:string; id: string; versionNumber: number; filename: string; sizeBytes: number; createdAt: string };
function History({ path, editable, revision, refresh, download }: { path: string; editable: boolean; revision: number; refresh: (text:string) => void; download:boolean }) {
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
      form.reset(); setSelection(undefined); refresh('Version uploaded.');
    } catch (failure) { setError(message(failure)); } finally { setBusy(false); }
  }
  return <>{editable && <form onSubmit={submit} className="org-inline">
    <label>New version file<input type="file" required accept=".txt,.pdf,.png,.jpg,.jpeg" disabled={busy} onChange={event => {
      const file=event.target.files?.[0]; setSelection(file ? { file, key: crypto.randomUUID() } : undefined);
    }} /></label><button disabled={busy || !selection}>Upload version</button>
    {busy && <progress aria-label="Version upload progress" max={100} value={progress} />}
  </form>}
    {error && <p role="alert">{error}</p>}
    {!download && <p>Details only. Your grants do not include downloads.</p>}
    <Pager<Version> path={path+'/versions'} revision={revision}>{versions => <ol className="org-list">{versions.map(v =>
      <li key={v.id}><strong>Version {v.versionNumber}</strong> · {v.filename} · {new Date(v.createdAt).toLocaleString()}
        <small className="checksum">{bytes(v.sizeBytes)} · SHA-256 {v.sha256}</small>
        {download && <button onClick={() => void saveFile(path+'/versions/'+v.id+'/content',v.filename).catch(err => {
          if (err?.name !== 'AbortError') setError(message(err));
        })}>Download version {v.versionNumber}</button>}
        {editable && <button disabled={busy} onClick={async()=>{
          if(!window.confirm('Make version '+v.versionNumber+' current as a new version? Sharing links will be revoked.')) return;
          setBusy(true);setError('');
          try {
            await authorizedRequest(path+'/versions/'+v.id+'/restore','POST');
            refresh('Restored as a new version.');
          } catch(e){
            setError(e instanceof RequestError && e.status===409 ? 'File changed. Reopen history and check the current version.' : message(e));
          } finally {setBusy(false);}
        }}>Restore version {v.versionNumber}</button>}</li>)}</ol>}</Pager>
  </>;
}

type Audience = 'USER' | 'DEPARTMENT' | 'TEAM' | 'ORGANIZATION';
type Recipient = { subjectType: Audience; subjectId: string; label: string; expiresAt?: string|null; allowDownload?: boolean };
type Assignment = Recipient & { expiresAt:string|null; allowDownload:boolean; editable: boolean; delegated: boolean; permissions: Permission[] };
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
  READ: 'Read file details and version history',
  WRITE: 'Rename and add content',
  DELETE: 'Archive files and delete empty folders',
  SHARE: 'Share read access with individuals',
  MANAGE_PERMISSIONS: 'Delegate selected data permissions to individuals',
  EDIT: 'Add versions only (legacy)'
};

function Sharing({ base, org, path, target, close }: {
  base: string; org: string; path: string; target: Target; close: () => void;
}) {
  const [notice, setNotice] = useState('');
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
  const [expiry,setExpiry]=useState('');
  const [download,setDownload]=useState(true);
  const endpoint = path + '/permissions';
  const { data, error: loadError } = useResource<Page<Assignment> & { delegable: Permission[] }>(
    endpoint + '?offset=' + offset + '&limit=' + size, revision);
  function pick(next?: Recipient, initial: Permission[] = ['READ']) {
    setExpiry(next?.expiresAt ? new Date(next.expiresAt).toISOString().slice(0,19) : '');
    setDownload(next?.allowDownload??true);
    setRecipient(next); setRights(initial); setError('');
  }
  async function change(subject: Recipient, permissions?: Permission[]) {
    setBusy(true); setError('');
    try {
      // A datetime-local control displays seconds. Keep the original precision on an unchanged edit.
      const unchanged = subject.expiresAt && new Date(subject.expiresAt).toISOString().slice(0,19) === expiry;
      const expiresAt = unchanged ? subject.expiresAt : expiry ? expiry+'Z' : null;
      await authorizedRequest(endpoint + '/' + subject.subjectType + '/' + subject.subjectId,
        permissions ? 'PUT' : 'DELETE', permissions ? { permissions, allowDownload:permissions.length>1 || download, expiresAt } : undefined);
      setOffset(0); setRevision(n => n + 1); pick();
      setNotice(permissions ? 'Permissions saved.' : 'Direct access revoked.');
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
      : 'Direct access includes version history. Links cover the current revision only.'} Removing a direct grant preserves access from other sources.</p>
    {notice && !recipient && <p role="status">{notice}</p>}
    {(error || loadError) && <p role="alert">{error || loadError}</p>}
    {!data && !loadError && <p role="status">Loading permissions…</p>}
    {data && (recipient ? <>
      <h3 className="recipient"><Users/>{recipient.label}</h3>
      <fieldset disabled={busy}><legend>Permissions</legend>
        {data.delegable.filter(p => (target.classification!=='CONFIDENTIAL' && recipient.subjectType === 'USER') || !['SHARE','MANAGE_PERMISSIONS'].includes(p))
          .map(p => <label key={p}><input type="checkbox" checked={rights.includes(p)} disabled={p === 'READ'}
            onChange={e => setRights(e.target.checked ? [...rights.filter(r => r !== 'EDIT'), p] : rights.filter(r => r !== p))} />
            {descriptions[p]}</label>)}
        {rights.includes('EDIT') && <label><input type="checkbox" checked onChange={() => setRights(['READ'])} />{descriptions.EDIT}</label>}
      </fieldset>
      <label>Expires at (UTC, optional)<input type="datetime-local" step="1" value={expiry} onChange={e=>setExpiry(e.target.value)}/></label>
      {rights.length===1 && <label><input type="checkbox" checked={download} onChange={e=>setDownload(e.target.checked)}/> Allow download</label>}
      <p>READ alone can be details only. Other permissions include download. Other grants can still allow it.</p>
      <p>Saving replaces this recipient’s direct permissions.{recipient.subjectType === 'USER' && ' Changing a delegate’s permissions removes their delegated shares here.'}</p>
      <div className="actions"><button className="primary" disabled={busy} onClick={() => void change(recipient, rights)}>Save permissions</button>
        <button disabled={busy} onClick={() => pick()}>Cancel</button></div>
    </> : <>
      {target.owned && target.kind==='documents' && target.classification!=='CONFIDENTIAL' &&
        <LinkManager path={path} base={base} modifiedAt={target.modifiedAt} isPublic={target.classification==='PUBLIC'}/>}
      <h3>Direct access</h3>
      {!data.items.length && <p>No direct assignments on this page.</p>}
      <ul className="org-list">{data.items.map(g => <li key={g.subjectType + g.subjectId}>
        <strong>{g.label} · {g.permissions.join(', ')}</strong> <small>{g.subjectType}{g.delegated && ' · Delegated'}{!g.allowDownload && ' · Details only'}{g.expiresAt && ' · Expires '+new Date(g.expiresAt).toLocaleString()}</small>
        {g.editable && <div className="actions">
          <button disabled={busy} onClick={() => pick(g, g.permissions)}>Edit permissions</button>
          <button disabled={busy} onClick={() => void change(g)}>Revoke access</button>
        </div>}</li>)}</ul>
      <div className="actions">
        {offset > 0 && <button disabled={busy} onClick={() => setOffset(offset - size)}>Previous grants</button>}
        {data.nextOffset !== null && <button disabled={busy} onClick={() => setOffset(data.nextOffset!)}>Next grants</button>}
      </div>
      <h3>Add or replace a grant</h3>
      <RecipientPicker base={base} org={org} owner={target.owned && target.classification!=='CONFIDENTIAL'} select={pick} />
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
    <button className="primary" disabled={pending || !crumbs} onClick={() => onMove(folder)}>Move here</button>
    <Pager<Folder> key={folder} path={base + '/folders' + locationQuery(folder)} revision={0}>{folders =>
      <ul className="destinations">{folders.filter(item => item.owned && (target.kind !== 'folders' || item.id !== target.id)).map(item => <li key={item.id}>
        <button disabled={pending} onClick={() => setFolder(item.id)}><FolderOpen/>Select {item.name}</button>
      </li>)}</ul>}
    </Pager>
  </>;
}

function Metadata({ path, saved }: { path: string; saved:()=>void }) {
  const { data, error } = useResource<FileItem>(path);
  if (error) return <p role="alert">{error}</p>;
  if (!data) return <p role="status">Loading metadata…</p>;
  return <><Governance file={data} path={path} saved={saved}/><dl>
    <dt>Access</dt><dd>{data.owned ? 'Owner' : data.permissions.join(' · ')}</dd>
    <dt>Download</dt><dd>{data.allowDownload?'Allowed':'Details only'}</dd>
    <dt>Filename</dt><dd>{data.filename}</dd>
    <dt>Original filename</dt><dd>{data.originalFilename}</dd>
    <dt>Content type</dt><dd>{data.contentType}</dd>
    <dt>Size</dt><dd>{data.sizeBytes} bytes</dd>
    <dt>SHA-256</dt><dd><code style={{ overflowWrap: 'anywhere' }}>{data.sha256}</code></dd>
    <dt>Created</dt><dd>{new Date(data.createdAt).toLocaleString()}</dd>
    <dt>Modified</dt><dd>{new Date(data.modifiedAt).toLocaleString()}</dd>
    <dt>Status</dt><dd>{data.status}</dd>
  </dl></>;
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
