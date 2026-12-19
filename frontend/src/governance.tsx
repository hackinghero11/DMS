import { useEffect, useState } from 'react';
import { useParams } from 'react-router-dom';
import { Download, ShieldCheck } from 'lucide-react';
import { authorizedDownload, authorizedRequest, RequestError } from './auth-api';
import { useWorkspace } from './workspace';

const levels = ['PUBLIC','INTERNAL','CONFIDENTIAL','RESTRICTED'] as const;
export type Classification = typeof levels[number];
export type FilterValues = Record<string,string>;

export function Advanced({ values, apply }: {values: FilterValues; apply: (v: FilterValues) => void}) {
  return <form className="filters" onSubmit={e => {
    e.preventDefault();
    const entries = new FormData(e.currentTarget);
    const next: FilterValues = {};
    entries.forEach((value,name) => {if (String(value).trim()) next[name] = String(value).trim();});
    apply(next);
  }}>
    <p>Combine with the search bar to filter visible files across this view. Dates are inclusive, in UTC.</p>
    <label>Tag<input name="tag" defaultValue={values.tag} maxLength={32}/></label>
    <label>Owner email<input type="email" name="owner" defaultValue={values.owner} maxLength={254}/></label>
    <label>File type<select name="fileType" defaultValue={values.fileType}>
      <option value="">Any type</option><option value="application/pdf">PDF</option>
      <option value="text/plain">Text</option><option value="image/png">PNG</option><option value="image/jpeg">JPEG</option>
    </select></label>
    <label>Classification<select name="classification" defaultValue={values.classification}>
      <option value="">All levels</option>{levels.map(t => <option key={t}>{t}</option>)}
    </select></label>
    {['created','modified'].map(field => <fieldset key={field}>
      <legend>{field === 'created' ? 'Created' : 'Modified'}</legend>
      <label>From<input type="date" name={field+'From'} defaultValue={values[field+'From']}/></label>
      <label>Through<input type="date" name={field+'To'} defaultValue={values[field+'To']}/></label>
    </fieldset>)}
    <div className="actions"><button>Apply filters</button>
      <button type="button" onClick={() => apply({})}>Reset filters</button></div>
  </form>;
}

type Policy = {classification: Classification; tags: string[]; owned: boolean; folderId: string | null};
export function Governance({ file, path, saved }: {file: Policy; path: string; saved: () => void}) {
  const [level, setLevel] = useState(file.classification);
  const [pending,setPending] = useState(false);
  const [error,setError] = useState('');
  if (!file.owned) return <p>{file.classification} · {file.tags.join(', ') || 'No tags'}</p>;
  return <form className="policy" onSubmit={async e => {
    e.preventDefault();
    const tags = String(new FormData(e.currentTarget).get('tags')).split(',').map(t => t.trim()).filter(Boolean);
    setPending(true); setError('');
    try {
      await authorizedRequest(path+'/governance','PUT',{classification:level,tags});
      saved();
    } catch (err) {
      setError(err instanceof RequestError && err.status===400 ? 'Check tag length, characters and count.' :
        'Unable to save. Close details and refresh your access.');
    } finally { setPending(false); }
  }}>
    <label>Classification<select value={level} onChange={e => setLevel(e.target.value as Classification)}>
      {levels.map(l => <option disabled={!!file.folderId && ['RESTRICTED','CONFIDENTIAL'].includes(l)} key={l}>{l}</option>)}
    </select></label>
    <p>{level==='RESTRICTED' ? 'Owner only. Saving removes every direct grant.' :
      level==='CONFIDENTIAL' ? 'Only direct personal data grants remain. Group, delegated and sharing grants will be removed.' :
      'PUBLIC alone grants no access. Only PUBLIC files can have external links, when enabled.'}
      {level!==file.classification && ' Changing classification revokes all sharing links.'}
      {file.folderId && ' Move to My files root to use Confidential or Restricted.'}</p>
    <label>Tags<input name="tags" maxLength={420} defaultValue={file.tags.join(', ')} placeholder="finance, planning"/></label>
    <p>Up to 12 comma-separated tags, 32 characters each. Start with a letter or digit. Use English letters, digits, spaces, hyphens or underscores.</p>
    {error && <p role="alert">{error}</p>}
    <button disabled={pending}>Save classification and tags</button>
  </form>;
}

type Entry = {id:string; action:string; actorId:string|null; subjectId:string|null; outcome:string; occurredAt:string; requestId:string|null};
type Page = {items:Entry[];nextOffset:number|null};
export function AuditDashboard() {
  const {org} = useParams();
  const {notify} = useWorkspace();
  const [offset,setOffset] = useState(0);
  const [filters,setFilters] = useState('');
  const [refresh,setRefresh] = useState(0);
  const [result,setResult] = useState<{url:string;page?:Page;error?:string}>();
  const [busy,setBusy] = useState(false);
  const url = '/api/v1/organizations/'+encodeURIComponent(org ?? '')+'/audit?limit=25&offset='+offset+'&'+filters;
  useEffect(() => {
    let active = true;
    authorizedRequest<Page>(url).then(page => {if (active) setResult({url,page});},
      () => {if (active) setResult({url,error:'Audit unavailable. Check your filters and organization owner access.'});});
    return () => {active=false;};
  },[url,refresh]);
  async function download() {
    setBusy(true);
    try {
      const response = await authorizedDownload(url+'&export=true');
      const link = document.createElement('a');
      link.href = URL.createObjectURL(await response.blob());
      link.download = 'folio-audit.json';
      link.click();
      setTimeout(() => URL.revokeObjectURL(link.href),10000);
      notify('Audit export requested.');
    } catch {
      setResult({url,error:'Export unavailable. Refresh to check your access.'});
    } finally {setBusy(false);}
  }
  const page = result?.url === url ? result.page : undefined;
  return <main className="audit">
    <div className="heading"><h1><ShieldCheck/> Audit log</h1>
      <button disabled={busy || !page?.items.length} onClick={() => void download()}><Download/>Export page</button></div>
    <p>Organization events and activity on resources you can currently access. Export rechecks access and returns a fresh page of JSON.</p>
    <form className="org-inline" onSubmit={e => {
      e.preventDefault();
      const next = new URLSearchParams();
      new FormData(e.currentTarget).forEach((v,k) => {if (v) next.set(k,String(v).trim());});
      setResult(undefined);setOffset(0);setFilters(next.toString());setRefresh(n=>n+1);
    }}>
      <label>Action<input name="action" placeholder="DOCUMENT_UPLOADED" maxLength={40} pattern="[A-Z_]+"/></label>
      <label>Actor ID<input name="actor" maxLength={36} placeholder="User UUID"/></label>
      <label>Outcome<select name="outcome"><option value="">All outcomes</option><option>SUCCESS</option><option>DENIED</option><option>FAILURE</option></select></label>
      <button>Filter events</button>
    </form>
    {result?.url===url && result.error ? <p role="alert">{result.error}</p> : !page ? <div className="skeleton" role="status" aria-label="Loading audit"/> :
      <>{!page.items.length && <p>No visible events on this page.</p>}
        {page.items.map(item => <details key={item.id}>
          <summary><strong>{item.action}</strong><span className="role-chip">{item.outcome}</span> <time>{new Date(item.occurredAt).toLocaleString()}</time></summary>
          <dl><dt>Actor</dt><dd>{item.actorId ?? 'External visitor'}</dd><dt>Target</dt><dd>{item.subjectId ?? 'Withheld'}</dd>
          <dt>Request</dt><dd>{item.requestId ?? 'Historical event'}</dd></dl>
        </details>)}
        <div className="pagination"><button disabled={!offset} onClick={() => setOffset(offset-25)}>Previous</button>
          Page {offset/25+1}<button disabled={page.nextOffset===null} onClick={() => setOffset(page.nextOffset!)}>Next</button></div>
      </>}
  </main>;
}
