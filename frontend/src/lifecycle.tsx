import { useEffect, useLayoutEffect, useState } from 'react';
import { Link, useParams } from 'react-router-dom';
import { Activity, Link2, Trash2 } from 'lucide-react';
import { authorizedRequest, changeArchive, presentLink, RequestError } from './auth-api';
import { Modal, useWorkspace } from './workspace';

type Page<T> = {items: T[]; nextOffset: number|null};
type Entry = {id:string; filename:string; occurredAt:string; action:string; archivedAt:string; purgeAt:string|null};
type Issued = {id:string; token:string};
type Share = {id:string; external:boolean; expiresAt:string; protectedByPassword:boolean; allowDownload:boolean};
type Info = {filename:string; contentType:string; sizeBytes:number; allowDownload:boolean};
type Policy = {externalSharing:boolean};

function usePage<T>(path:string, revision:number) {
  const [offset,setOffset] = useState(0);
  const [result,setResult] = useState<{url:string; page?:Page<T>}>();
  const url = path+'?limit=25&offset='+offset;
  useEffect(()=>{
    let active=true;
    setResult(undefined);
    authorizedRequest<Page<T>>(url).then(page=>{if(active) setResult({url,page});},
      ()=>{if(active) setResult({url});});
    return ()=>{active=false;};
  },[url,revision]);
  const page = result?.url===url ? result.page : undefined;
  const controls = !page ? result?.url===url ? <p role="alert">Could not load this view. Refresh to check access.</p>
    : <div role="status" className="skeleton" aria-label="Loading"/> :
    (offset>0 || page.nextOffset!==null) && <div className="pagination">
      <button disabled={!offset} onClick={()=>setOffset(offset-25)}>Previous</button>
      <button disabled={page.nextOffset===null} onClick={()=>setOffset(page.nextOffset!)}>Next</button>
    </div>;
  return {page,controls,first:()=>setOffset(0)};
}

const labels:Record<string,string> = {
  DOCUMENT_UPLOADED:'Uploaded', VERSION_ADDED:'New version', DOCUMENT_VERSION_RESTORED:'Version restored',
  DOCUMENT_RECOVERED:'Recovered', DOCUMENT_GRANT_SET:'Access updated', DOCUMENT_GRANT_REVOKED:'Access revoked',
  DOCUMENT_GRANTS_REVOKED:'Sharing reduced', DOCUMENT_LINK_CREATED:'Link created', DOCUMENT_LINK_REVOKED:'Link revoked'
};

export function Lifecycle({trash=false}:{trash?:boolean}) {
  const {org}=useParams();
  const {notify}=useWorkspace();
  const [revision,refresh]=useState(0);
  const [confirm,setConfirm]=useState<Entry>();
  const [error,setError]=useState('');
  const [busy,setBusy]=useState(false);
  const path='/api/v1/organizations/'+encodeURIComponent(org??'')+(trash?'/trash':'/activity');
  const {page,controls,first}=usePage<Entry>(path,revision);
  async function change(item:Entry, permanent:boolean) {
    setBusy(true); setError('');
    try {
      await changeArchive(path,item,permanent);
      notify(permanent?'Permanent deletion queued.':'Restored privately to My files.');
    } catch { setError('This archive may have changed, expired or become unavailable. Check the refreshed list.'); }
    finally { setBusy(false);setConfirm(undefined);first();refresh(n=>n+1); }
  }
  return <main className="lifecycle">
    <h1>{trash?<><Trash2/> Recycle bin</>:<><Activity/> Activity</>}</h1>
    <p>{trash?'Only files you own appear here. Restoring keeps all versions and removes previous sharing.':
      'Recent activity on files you can currently access.'}</p>
    {error && <p role="alert">{error}</p>}
    {page && (page.items.length===0 ? <p className="empty">{trash?'No deleted files here.':'No activity on this page.'}</p> :
      <ul className="org-list">{page.items.map(item=><li key={item.id}>
        <div><strong>{item.filename}</strong>
        <small>{trash?'Archived '+new Date(item.archivedAt).toLocaleString()+' · '+
          (item.purgeAt?'Deletes '+new Date(item.purgeAt).toLocaleString():'No automatic deletion'):
          labels[item.action]+' · '+new Date(item.occurredAt).toLocaleString()}</small></div>
        {trash && <div className="actions"><button disabled={busy} onClick={()=>void change(item,false)}>Restore file</button>
          <button disabled={busy} className="danger" onClick={()=>setConfirm(item)}>Delete forever</button></div>}
      </li>)}</ul>)}
    {controls}
    {confirm && <Modal title="Permanently delete file?" close={()=>setConfirm(undefined)} busy={busy}>
      <p>All versions of <strong>{confirm.filename}</strong> will be queued for removal. This cannot be undone.</p>
      <button className="destructive" disabled={busy} onClick={()=>void change(confirm,true)}>Confirm permanent deletion</button>
    </Modal>}
  </main>;
}

export function SharingPolicy({path}:{path:string}) {
  const url=path+'/sharing-policy';
  const [policy,setPolicy]=useState<Policy>();
  const [busy,setBusy]=useState(false);
  const [error,setError]=useState('');
  useEffect(()=>{authorizedRequest<Policy>(url).then(setPolicy,()=>setError('Could not load sharing policy.'));},[url]);
  async function update(enabled:boolean) {
    if(!window.confirm(enabled?'Allow document owners to issue anonymous links for PUBLIC files?':
      'Disable anonymous links and revoke all existing external links?')) return;
    setBusy(true); setError('');
    try {
      const next={externalSharing:enabled};
      await authorizedRequest(url,'PUT',next);
      setPolicy(next);
    } catch { setError('Sharing policy could not be changed.'); } finally { setBusy(false); }
  }
  return <details className="link-options"><summary>External sharing policy</summary>
    <p>Anonymous links are limited to PUBLIC files. Disabling this policy revokes all external links.</p>
    {policy && <button disabled={busy} onClick={()=>void update(!policy.externalSharing)}>
      {policy.externalSharing?'Disable external links':'Enable external links'}</button>}
    {error && <p role="alert">{error}</p>}
  </details>;
}

export function LinkManager({path,base,isPublic,modifiedAt}:{path:string;base:string;isPublic:boolean;modifiedAt?:string}) {
  const [revision,refresh]=useState(0);
  const [external,setExternal]=useState(false);
  const [created,setCreated]=useState('');
  const [busy,setBusy]=useState(false);
  const [error,setError]=useState('');
  const url=path+'/links';
  const {page,controls,first}=usePage<Share>(url,revision);
  useEffect(()=>{
    if(isPublic) authorizedRequest<Policy>(base+'/sharing-policy').then(p=>setExternal(p.externalSharing),()=>setExternal(false));
  },[base,isPublic]);
  async function change(form?: HTMLFormElement,id?:string) {
    setBusy(true);setError('');setCreated('');
    try {
      if(form) {
        const data=new FormData(form);
        const result=await authorizedRequest<Issued>(url,'POST',{
          expectedModifiedAt:modifiedAt,
          expiresAt:new Date(Date.now()+Number(data.get('hours'))*3600000).toISOString(),
          external:data.has('external'),allowDownload:data.has('download'),password:data.get('password')||null
        });
        form.reset();
        setCreated(location.origin+'/share#'+result.token);
      } else await authorizedRequest(url+'/'+id,'DELETE');
      refresh(n=>n+1);first();
    } catch(e) {
      setError(e instanceof RequestError && e.status===409 ? 'File or policy changed. Refresh and check the current version before sharing.' :
        'Check the password length, sharing policy and your access.');
    }
    finally {setBusy(false);}
  }
  return <details className="link-options">
    <summary><Link2/> Sharing links</summary>
    <p>Share this revision only. A new version, rename, classification change or archival revokes the link.</p>
    <form onSubmit={e=>{e.preventDefault();void change(e.currentTarget);}}>
      <label>Link lifetime<select name="hours" defaultValue="24">
        <option value="1">1 hour</option><option value="24">1 day</option><option value="168">7 days</option>
      </select></label>
      <label>Optional link password<input type="password" name="password" autoComplete="new-password"
        minLength={12} maxLength={72} placeholder="12 characters minimum, 72 bytes maximum"/></label>
      <fieldset>
        <label><input type="checkbox" name="download"/>Allow file download</label>
        {external && <label><input type="checkbox" name="external"/>Allow anyone with this link, including anonymous visitors</label>}
      </fieldset>
      <p>Active members only unless anonymous access is selected. Without download, recipients see file details only.</p>
      <button disabled={busy}>Create link</button>
    </form>
    {created && <label>Copy this private link now. It will not be shown again.
      <input readOnly value={created} onFocus={e=>e.currentTarget.select()} aria-label="Private sharing link"/></label>}
    {error && <p role="alert">{error}</p>}
    <ul className="org-list">{page?.items.map(l=><li key={l.id}>
      <strong>{l.external?'External':'Members'} · {l.allowDownload?'Download':'Details only'}</strong>
      <p>Expires {new Date(l.expiresAt).toLocaleString()}{l.protectedByPassword?' · Password required':''}</p>
      <button disabled={busy} onClick={()=>void change(undefined,l.id)}>Revoke link</button>
    </li>)}</ul>{controls}
  </details>;
}

export function SharedLink({signedIn}:{signedIn:boolean}) {
  const [link,setLink] = useState(() => ({token:window.location.hash.slice(1), revision:0}));
  useLayoutEffect(() => {
    const clearFragment = () => window.history.replaceState(window.history.state,'','/share');
    const replaceLink = () => {
      const token = window.location.hash.slice(1);
      clearFragment();
      setLink(previous => ({token,revision:previous.revision+1}));
    };
    clearFragment();
    window.addEventListener('hashchange',replaceLink);
    return () => window.removeEventListener('hashchange',replaceLink);
  },[]);
  return <LinkReader key={link.revision} signedIn={signedIn} token={link.token}/>;
}

function LinkReader({token,signedIn}:{token:string;signedIn:boolean}) {
  const [reader] = useState(() => new AbortController());
  useLayoutEffect(() => () => reader.abort(),[reader]);
  const [info,setInfo]=useState<Info>();
  const [error,setError]=useState('');
  const [busy,setBusy]=useState(false);
  async function open(form:HTMLFormElement) {
    setBusy(true);setError('');
    try {
      const response=await presentLink(signedIn,!!info,{token,password:String(new FormData(form).get('password')||'')},reader.signal);
      if(!info) setInfo(await response.json());
      else {
        const a=document.createElement('a');
        const file=await response.blob();
        if (reader.signal.aborted) return;
        a.href=URL.createObjectURL(file);
        a.download=info.filename;a.click();
        setTimeout(()=>URL.revokeObjectURL(a.href),10000);
      }
    } catch(e) {
      setInfo(undefined);
      setError(e instanceof RequestError && e.status===429?'Too many attempts. Try again later.':
        'Link unavailable. Check the password or sign in and reopen the original link.');
    } finally {setBusy(false);}
  }
  return <main className="account-card">
    <h1>Shared file</h1>
    {!signedIn && <p>For member links, <Link to="/login">sign in</Link> and reopen your original link.</p>}
    {info && <p><strong>{info.filename}</strong> · {info.contentType} · {info.sizeBytes} bytes</p>}
    <form onSubmit={e=>{e.preventDefault();void open(e.currentTarget);}}>
      <label hidden={!!info}>Link password, if required<input type="password" name="password" autoComplete="off" maxLength={72}/></label>
      {error && <p role="alert">{error}</p>}
      {info && !info.allowDownload ? <p>Details only. File download is disabled.</p>:
        <button disabled={busy}>{info?'Download shared file':'Open shared file'}</button>}
    </form>
  </main>;
}
