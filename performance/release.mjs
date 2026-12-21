// Fixed to a seeded local demo project. Never supply a remote URL.
import {readFileSync} from 'node:fs';
import {execFileSync,spawn} from 'node:child_process';
import {randomUUID} from 'node:crypto';
import {once} from 'node:events';
import {setTimeout as wait} from 'node:timers/promises';
const {org,doc,owner,peer}=JSON.parse(readFileSync('.env.demo-users'));
const tenant=org.split('/').at(-1), id=doc.split('/').at(-1);
if(![tenant,id].every(s=>/^[0-9a-f-]{36}$/.test(s)))throw Error('Bad fixture');
const base='http://127.0.0.1:18088/api/v1';
async function login(user){
 const r=await fetch(base+'/auth/csrf');
 const response=await fetch(base+'/auth/login',{method:'POST',body:JSON.stringify(user),headers:{
 'Content-Type':'application/json','X-CSRF-TOKEN':(await r.json()).token,Cookie:r.headers.get('set-cookie').split(';')[0]}});
 if(!response.ok)throw Error('Demo login failed');
 return (await response.json()).accessToken;
}
const writer=await login(owner),reader=await login(peer);
const info=await (await fetch(base+doc,{headers:{Authorization:'Bearer '+writer}})).json();
const folder=info.folderId;
if(!/^[0-9a-f-]{36}$/.test(folder))throw Error('Missing folder');
const run=(args,input)=>execFileSync('docker',args,{input,encoding:'utf8'}).trim();
const sql=input=>run(['exec','-i','folio-rc8-postgres-1','sh','-ec','psql -qAt -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d dms'],input);
const report=()=>sql("SELECT state,count(*),sum(size_bytes),sum(refs) FROM dms.stored_content WHERE organization_id='"+tenant+"' GROUP BY state;");
for(const [workers,branches] of [[2,10],[5,90]]){
 const prefix=randomUUID().slice(0,8);
 sql(`WITH RECURSIVE t(id,parent_id,i,n) AS (
 SELECT gen_random_uuid(),'${folder}'::uuid,i,1 FROM generate_series(1,${branches}) i
 UNION ALL SELECT gen_random_uuid(),id,i,n+1 FROM t WHERE n<10)
 INSERT INTO dms.folders(organization_id,owner_id,id,parent_id,name)
 SELECT f.organization_id,f.owner_id,t.id,t.parent_id,'${prefix}-'||i||'-'||n FROM t
 JOIN dms.folders f ON f.organization_id='${tenant}' AND f.id='${folder}'; ANALYZE dms.folders;`);
 console.log('workers',workers,'folders',sql("SELECT count(*) FROM dms.folders WHERE organization_id='"+tenant+"';"),report());
 const child=spawn('docker',['run','--rm','-i','--network','folio-rc8_default','-e','WORKERS='+workers,'grafana/k6:1.4.2','run','--quiet','--no-usage-report','-'],{stdio:['pipe','inherit','inherit']});
 const done=once(child,'exit');
 child.stdin.end(readFileSync('performance/release.js','utf8')+'\nconst fixture='+JSON.stringify({writer,reader,id,org,folder,body:'Aurora field survey, July. Synthetic training data.\n'})+';');
 const sample=spawn('docker',['stats','--no-stream','--format','{{.Name}} {{.CPUPerc}} {{.MemUsage}}','folio-rc8-backend-1','folio-rc8-postgres-1'],{stdio:'inherit'});
 const stats=once(sample,'exit');
 const meter=spawn('docker',['exec','folio-rc8-backend-1','sh','-c',`for i in 1 2 3 4 5 6; do printf 'X-Management-Token: %s\\n' "$DMS_MANAGEMENT_TOKEN" | curl -fs -H @- http://127.0.0.1:8080/actuator/metrics/hikaricp.connections.active; echo; sleep .25; done`]);
 let values='';
 meter.stdout.on('data',b=>values+=b);
 await once(meter,'exit');
 console.log('active connections',values.trim().split('\n').filter(Boolean).map(x=>JSON.parse(x).measurements[0].value));
 await stats;
 if((await done)[0])throw Error('k6 threshold failed');
 await wait(7000);console.log(report());
}
