import { SharingPolicy } from './lifecycle';
import { useEffect, useState } from 'react';
import type { FormEvent, ReactNode } from 'react';
import { Link, useNavigate, useParams } from 'react-router-dom';
import { authorizedRequest, RequestError } from './auth-api';
import { useWorkspace } from './workspace';
import { Building2, ChevronRight } from 'lucide-react';

const api = '/api/v1/organizations';
const pageSize = 25;
type Role = 'OWNER' | 'ADMIN' | 'MEMBER';
type Organization = { id: string; name: string; role: Role };
type Unit = { id: string; name: string };
type Member = { userId: string; email: string; role: Role };
type Page<T> = { items: T[]; nextOffset: number | null };
type Load<T> = { data?: T; error?: string };

function message(error: unknown) {
  if (error instanceof RequestError) {
    if (error.status === 404) return 'This resource or invitation is unavailable.';
    if (error.status === 403) return 'You do not have permission for this action, or the request could not be verified.';
    if (error.status === 409) return 'This change conflicts with the current state. Check the name, assignments, or owner roles.';
    if (error.status === 400) return 'Check the submitted values and try again.';
    if (error.status === 401) return 'Your session expired. Return to the account dashboard to sign in again.';
  }
  return 'The request could not be completed. Please try again.';
}

function useLoad<T>(path: string, revision: number) {
  const [result, setResult] = useState<Load<T>>({});
  useEffect(() => {
    let cancelled = false;
    setResult({});
    authorizedRequest<T>(path).then(
      data => { if (!cancelled) setResult({ data }); },
      error => { if (!cancelled) setResult({ error: message(error) }); },
    );
    return () => { cancelled = true; };
  }, [path, revision]);
  return result;
}

function useAction(onSuccess: () => void) {
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');
  const { notify } = useWorkspace();
  async function run(operation: () => Promise<unknown>) {
    setBusy(true);
    setError('');
    try {
      await operation();
      onSuccess();
      notify('Changes saved.');
    } catch (failure) {
      setError(message(failure));
    } finally {
      setBusy(false);
    }
  }
  return { run, busy, error };
}

function ListPage<T>({ path, revision, render }: {
  path: string; revision: number; render: (items: T[]) => ReactNode;
}) {
  const [offset, setOffset] = useState(0);
  const { data, error } = useLoad<Page<T>>(path + '?limit=' + pageSize + '&offset=' + offset, revision);
  if (error) return <p role="alert">{error}</p>;
  if (!data) return <div className="skeleton" role="status" aria-label="Loading"/>;
  return <>
    {data.items.length ? render(data.items) : <p>No results.</p>}
    {(offset > 0 || data.nextOffset !== null) && <div className="actions">
      <button type="button" disabled={offset === 0} onClick={() => setOffset(Math.max(0, offset - pageSize))}>Previous</button>
      <button type="button" disabled={data.nextOffset === null} onClick={() => setOffset(data.nextOffset ?? offset)}>Next</button>
    </div>}
  </>;
}

export function OrganizationHome() {
  return <main className="org-page">

    <h1>Organizations</h1>
    <nav className="actions" aria-label="Organization actions">
      <Link to="/organizations/new">Create organization</Link>
      <Link to="/organizations/join">Join with an invitation</Link>
    </nav>
    <h2>Switch organization</h2>
    <ListPage<Organization> path={api} revision={0} render={items =>
      <WorkspaceRows items={items} />}
    />
  </main>;
}

function WorkspaceRows({items}: {items: Organization[]}) {
  return <ul className="workspaces">{items.map(org => <li key={org.id}>
    <Link aria-label={org.name} to={'/organizations/' + org.id}><Building2/><span>{org.name}</span><small>{org.role}</small><ChevronRight/></Link>
  </li>)}</ul>;
}

export function WorkspaceList() {
  return <><ListPage<Organization> path={api} revision={0} render={items => <WorkspaceRows items={items}/>}/>
    <div className="actions"><Link to="/organizations/new">Create organization</Link><Link to="/organizations/join">Join with an invitation</Link></div></>;
}

export function OrganizationForm({ mode }: { mode: 'new' | 'join' }) {
  const navigate = useNavigate();
  const { run, busy, error } = useAction(() => {});
  const creating = mode === 'new';
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault();
    const input = String(new FormData(event.currentTarget).get('value')).trim();
    void run(async () => {
      const org = await authorizedRequest<Organization>(creating ? api : api + '/invitations/accept',
        'POST', creating ? { name: input } : { token: input });
      navigate('/organizations/' + org.id);
    });
  }
  return <main>
    <p><Link to="/organizations">Back to organizations</Link></p>
    <h1>{creating ? 'Create organization' : 'Join organization'}</h1>
    <form onSubmit={submit}>
      <label htmlFor="org-value">{creating ? 'Organization name' : 'Invitation code'}</label>
      <input id="org-value" name="value" maxLength={creating ? 120 : 200} autoComplete="off" required />
      {error && <p role="alert">{error}</p>}
      <button disabled={busy}>{creating ? 'Create organization' : 'Accept invitation'}</button>
    </form>
  </main>;
}

export function OrganizationDashboard() {
  const { org } = useParams<Required<{ org: string }>>();
  return <OrganizationView key={org} path={api + '/' + encodeURIComponent(org ?? '')} />;
}

function OrganizationView({ path }: { path: string }) {
  const [revision, setRevision] = useState(0);
  const [panel, setPanel] = useState<'members' | 'departments'>('members');
  const { data, error } = useLoad<Organization>(path, revision);
  const reload = () => setRevision(value => value + 1);
  return <main className="org-page">
    {error && <p role="alert">{error}</p>}
    {!data && !error && <p role="status">Loading organization…</p>}
    {data && <>
      <div className="workspace-heading"><div><span className="section-label">Organization workspace</span><h1>{data.name}</h1><span className="role-chip">Your role: {data.role}</span></div>
      <Link className="primary" to={'/organizations/' + data.id + '/files'}>Open explorer</Link></div>
      <div className="directory-layout"><nav className="directory-nav" aria-label="Organization directory">
        <span className="section-label">Directory</span>
        <button aria-pressed={panel === 'members'} onClick={() => setPanel('members')}>Members</button>
        <button aria-pressed={panel === 'departments'} onClick={() => setPanel('departments')}>Departments and teams</button>
      </nav>
      {panel === 'members'
        ? <Members path={path} role={data.role} revision={revision} reload={reload} />
        : <Units path={path + '/departments'} roster={path + '/members'} kind="Department"
            canManage={data.role !== 'MEMBER'} />}</div>
    </>}
  </main>;
}

function Members({ path, role, revision, reload }: { path: string; role: Role; revision: number; reload: () => void }) {
  const { run, error, busy } = useAction(reload);
  return <section>
    <h2>Members</h2>
    {role === 'OWNER' && <SharingPolicy path={path}/>}
    {role !== 'MEMBER' && <Invite path={path} />}
    {error && <p role="alert">{error}</p>}
    <ListPage<Member> path={path + '/members'} revision={revision} render={items => <ul className="org-list roster">
      {items.map(member => <li key={member.userId}>
        <div className="member-identity"><span className="avatar" aria-hidden="true">{member.email.slice(0,2).toUpperCase()}</span><p>{member.email} · {member.role}</p></div>
        {role === 'OWNER' && <form className="org-inline" onSubmit={event => {
          event.preventDefault();
          const nextRole = new FormData(event.currentTarget).get('role');
          void run(() => authorizedRequest(path + '/members/' + member.userId + '/role', 'PUT', { role: nextRole }));
        }}>
          <label><select aria-label={'Role for ' + member.email} name="role" defaultValue={member.role}>
            <option>MEMBER</option><option>ADMIN</option><option>OWNER</option>
          </select></label>
          <button disabled={busy}>Save role</button>
        </form>}
        {(role === 'OWNER' || (role === 'ADMIN' && member.role === 'MEMBER')) &&
          <button className="danger" disabled={busy} onClick={() => {
            if (window.confirm('Deactivate membership for ' + member.email + '?')) {
              void run(() => authorizedRequest(path + '/members/' + member.userId, 'DELETE'));
            }
          }}>Deactivate membership</button>}
      </li>)}
    </ul>} />
  </section>;
}

function Invite({ path }: { path: string }) {
  const [invitation, setInvitation] = useState<{ token: string; expiresAt: string }>();
  const { run, error, busy } = useAction(() => {});
  return <section aria-label="Invite a member">
    <form className="org-inline" onSubmit={event => {
      event.preventDefault();
      const email = String(new FormData(event.currentTarget).get('email')).trim();
      setInvitation(undefined);
      void run(async () => setInvitation(await authorizedRequest(path + '/invitations', 'POST', { email })));
    }}>
      <label>Invite email<input placeholder="name@company.com" name="email" type="email" maxLength={254} required /></label>
      <button disabled={busy}>Create invitation</button>
    </form>
    {error && <p role="alert">{error}</p>}
    {invitation && <div>
      <label>Invitation code<input readOnly value={invitation.token} onFocus={event => event.target.select()} /></label>
      <p>Share this code privately with the invitee. It expires {new Date(invitation.expiresAt).toLocaleString()}.</p>
      <button onClick={() => setInvitation(undefined)}>Hide invitation code</button>
    </div>}
  </section>;
}

type UnitsProps = { path: string; roster: string; kind: 'Department' | 'Team'; canManage: boolean; parentRevision?: number };

function Units({ path, roster, kind, canManage, parentRevision = 0 }: UnitsProps) {
  const [selected, setSelected] = useState('');
  const [revision, setRevision] = useState(0);
  const { run, error, busy } = useAction(() => setRevision(value => value + 1));
  function save(event: FormEvent<HTMLFormElement>, id?: string) {
    event.preventDefault();
    const form = event.currentTarget;
    const name = String(new FormData(form).get('name')).trim();
    void run(async () => {
      await authorizedRequest(path + (id ? '/' + id : ''), id ? 'PUT' : 'POST', { name });
      if (!id) form.reset();
    });
  }
  const name = kind.toLowerCase();
  return <section>
    <h2>{kind}s</h2>
    {error && <p role="alert">{error}</p>}
    {canManage && <form className="org-inline" onSubmit={save}>
      <label>New {name} name<input name="name" maxLength={120} required /></label>
      <button disabled={busy}>Create {name}</button>
    </form>}
    <ListPage<Unit> path={path} revision={revision + parentRevision} render={items => <ul className="org-list">
      {items.map(unit => <li key={unit.id}>
        <h3>{unit.name}</h3>
        <button aria-expanded={selected === unit.id} onClick={() => setSelected(selected === unit.id ? '' : unit.id)}>
          {selected === unit.id ? 'Close' : 'Open'} {unit.name}
        </button>
        {selected === unit.id && <>
          {canManage && <div className="actions">
            <form className="org-inline" onSubmit={event => save(event, unit.id)}>
              <label>Rename {name}<input name="name" defaultValue={unit.name} maxLength={120} required /></label>
              <button disabled={busy}>Save name</button>
            </form>
            <button disabled={busy} onClick={() => {
              if (window.confirm('Deactivate ' + unit.name + ' and its assignments?')) {
                void run(() => authorizedRequest(path + '/' + unit.id, 'DELETE'));
              }
            }}>Deactivate {name}</button>
          </div>}
          <UnitRoster path={path + '/' + unit.id + '/members'} roster={roster} canManage={canManage}
            teams={kind === 'Department' ? path + '/' + unit.id + '/teams' : undefined} />
        </>}
      </li>)}
    </ul>} />
  </section>;
}

function UnitRoster({ path, roster, canManage, teams }: { path: string; roster: string; canManage: boolean; teams?: string }) {
  const [revision, setRevision] = useState(0);
  const [choosing, setChoosing] = useState(false);
  const { run, busy, error } = useAction(() => setRevision(value => value + 1));
  const { data: me } = useLoad<{ id: string }>('/api/v1/auth/me', 0);
  const assign = (member: Member, active: boolean) =>
    void run(() => authorizedRequest(path + '/' + member.userId, 'PUT', { active }));
  return <section>
    <h4>Assigned members</h4>
    {error && <p role="alert">{error}</p>}
    <ListPage<Member> path={path} revision={revision} render={items => <ul>
      {items.map(member => <li key={member.userId}>{member.email}{canManage &&
        <> <button disabled={busy} onClick={() => assign(member, false)}>Unassign</button></>}</li>)}
    </ul>} />
    {canManage && <button aria-expanded={choosing} onClick={() => setChoosing(!choosing)}>
      {choosing ? 'Close member picker' : 'Assign a member'}
    </button>}
    {choosing && <ListPage<Member> path={roster} revision={revision} render={items => <ul>
      {items.map(member => <li key={member.userId}>{member.email}{' '}
        {member.userId === me?.id ? 'Another manager must assign you.' :
          <button disabled={busy || !me} onClick={() => assign(member, true)}>Assign</button>}
      </li>)}
    </ul>} />}
    {teams && <Units path={teams} roster={path} kind="Team" canManage={canManage} parentRevision={revision} />}
  </section>;
}
