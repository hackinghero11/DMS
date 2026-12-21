// Node 24, Docker Compose v2 and tar. Run from repository root on the Docker host.
import {verifySettings,drillSettings} from './recovery-config.mjs';
import {spawnSync} from 'node:child_process';
import {createReadStream,createWriteStream,openSync,closeSync,mkdtempSync,rmSync,
  readFileSync,writeFileSync,copyFileSync,statSync,appendFileSync,existsSync,readSync} from 'node:fs';
import {randomBytes,createCipheriv,createDecipheriv} from 'node:crypto';
import {pipeline} from 'node:stream/promises';
import {mkdirSync} from 'node:fs';
import {join} from 'node:path';
import {tmpdir} from 'node:os';

const [mode,archive,project,envfile]=process.argv.slice(2);
const key=process.env.FOLIO_BACKUP_KEY;
if(!/^[a-f0-9]{64}$/.test(key??'') || !archive || !['save','save-s3','validate','restore','settings'].includes(mode))
  throw Error('Supply FOLIO_BACKUP_KEY (64 random hex digits) and save|save-s3|validate|restore|settings ARCHIVE [PROJECT ENVFILE]');
const root=mkdtempSync(join(tmpdir(),'folio-'));
const file=name=>join(root,name);
const env=Object.fromEntries(Object.entries(process.env).filter(([k])=>! /^(DMS_|FOLIO_|COMPOSE_|AWS_)/.test(k)));
function run(cmd,args,io={}){
  const r=spawnSync(cmd,args,{env,encoding:'utf8',maxBuffer:32*1024*1024,...io});
  if(r.status!==0)throw Error(cmd+' failed ('+r.status+'). Check disk, tool availability and service status.');
  return r.stdout?.trim();
}
const docker=(args,io)=>run('docker',args,io);
const dc=(p,e)=>['compose','--env-file',e,'-p',p,'-f','compose.release.yaml','-f','compose.demo.yaml'];
const db=(p,command)=>['exec','-i',p+'-postgres-1','sh','-ec',command];
const sql=(p,input)=>docker(db(p,'psql -X -qAt -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d dms'),{input});
function transfer(args,name,output){
  const fd=openSync(file(name),output?'wx':'r',0o600);
  try{docker(args,{stdio:output?['ignore',fd,'inherit']:[fd,'ignore','inherit']})}
  finally{closeSync(fd)}
}
const volume=(p,ro)=>['run','--rm','-i','--network','none','-v',p+'_document-files:/payload'+(ro?':ro':''),'postgres:18.7-alpine'];
const manifest=p=>sql(p,"SELECT sha256||'  '||object_key FROM dms.stored_content WHERE provider='LOCAL' AND refs>0 ORDER BY object_key;");
function checkFiles(p){
  const checks=manifest(p);
  if(checks)docker([...volume(p,true),'sh','-ec','cd /payload; sha256sum -c - >/dev/null'],{input:checks+'\n'});
}
function variables(lines){
  return Object.fromEntries(lines.filter(line=>/^[A-Za-z_][A-Za-z0-9_]*=/.test(line)).map(line=>{
    const split=line.indexOf('=');
    return [line.slice(0,split),line.slice(split+1)];
  }));
}
const settingsOf=path=>variables(readFileSync(path,'utf8').split(/\r?\n/));
const containerEnv=id=>variables(JSON.parse(docker(['inspect','--format','{{json .Config.Env}}',id])));
function verifySource(id,settings){
  // Inspect locally. Never print container configuration, even on mismatches.
  const source=containerEnv(id);
  const pg=containerEnv(project+'-postgres-1');
  verifySettings(source,pg,settings,mode);
}
function objectCopy(p,settings,upload){
  // Read only expected immutable object IDs. CLI never lists a bucket or deletes data.
  const rows=sql(p,"SELECT object_key||' '||sha256 FROM dms.stored_content WHERE provider='S3' AND refs>0;");
  if(!rows)return;
  if(rows.split('\n').some(x=>!/^[0-9a-f-]{36} [0-9a-f]{64}$/.test(x.trim())))throw Error('Unexpected object manifest');
  const secret=settingsOf(settings);
  const local=upload || secret.DMS_DEMO_BUCKET_INIT==='true';
  const bucket=local?'folio-demo':secret.DMS_S3_BUCKET;
  if(!bucket || (!local && (!secret.AWS_ACCESS_KEY_ID || !secret.AWS_SECRET_ACCESS_KEY)))throw Error('Explicit bucket and credentials required');
  const aws={AWS_ACCESS_KEY_ID:local?'folio_demo':secret.AWS_ACCESS_KEY_ID,
    AWS_SECRET_ACCESS_KEY:local?secret.DMS_MINIO_PASSWORD:secret.AWS_SECRET_ACCESS_KEY,
    AWS_DEFAULT_REGION:local?'us-east-1':secret.AWS_REGION||'us-east-1',
    BUCKET:bucket};
  if(!local && secret.AWS_SESSION_TOKEN)aws.AWS_SESSION_TOKEN=secret.AWS_SESSION_TOKEN;
  if(local||secret.DMS_S3_ENDPOINT)aws.AWS_ENDPOINT_URL=local?'http://minio:9000':secret.DMS_S3_ENDPOINT;
  const script=`set -eu
cd /objects
${upload?'aws s3 mb s3://folio-demo >/dev/null':''}
while read -r key sum; do
  ${upload?'':'aws s3 cp "s3://$BUCKET/$key" "$key" --only-show-errors'}
  echo "$sum  $key" | sha256sum -c - >/dev/null
  ${upload?'aws s3 cp "$key" "s3://folio-demo/$key" --only-show-errors':''}
done`;
  docker(['run','--rm','-i','--network',p+'_default','-v',file('s3')+':/objects'+(upload?':ro':''),
    ...Object.keys(aws).flatMap(k=>['-e',k]),'--entrypoint','/bin/sh','amazon/aws-cli:2.27.49','-c',script],
    {env:{...env,...aws},input:rows.replaceAll('\r','')+'\n'});
}
async function save(){
  if(!/^folio-[a-z0-9-]+$/.test(project??'') || !envfile || existsSync(archive))throw Error('Use a folio-* project, its settings and a new archive path');
  const id=project+'-backend-1';
  const mount=docker(['inspect','--format','{{range .Mounts}}{{if eq .Destination "/var/lib/dms"}}{{.Name}}{{end}}{{end}}',id]);
  const active=()=>docker(['ps','--filter','label=com.docker.compose.project='+project,'--filter','label=com.docker.compose.service=backend','--format','{{.Names}}']);
  if(active()!==id || mount!==project+'_document-files')throw Error('Require one running release writer on the named volume');
  copyFileSync(envfile,file('settings'));
  verifySource(id,settingsOf(file('settings')));
  const writer=docker(['inspect','--format','{{.Id}}',id]);
  const started=()=>docker(['inspect','--format','{{.State.StartedAt}}',writer]);
  const generation=started();
  docker(['stop','--time','60',writer]);
  try{
    mkdirSync(file('s3'));
    if(mode==='save-s3')objectCopy(project,file('settings'),false);
    else if(sql(project,"SELECT count(*) FROM dms.stored_content WHERE provider='S3' AND refs>0;")!=='0')
      throw Error('S3 content detected. Use save-s3.');
    checkFiles(project);
    transfer(db(project,'pg_dump -Fc -U "$POSTGRES_USER" dms'),'db',true);
    transfer([...volume(project,true),'tar','-C','/payload','-cf','-','.'],'objects',true);
    if(active() || started()!==generation || docker(['inspect','--format','{{.Id}}',id])!==writer)throw Error('Writer restarted; discard backup');
  }finally{docker(['start',writer])}
  run('tar',['-cf',file('bundle'),'-C',root,'settings','db','objects','s3']);
  if(statSync(file('bundle')).size > 2**36 - 32)throw Error('Backup exceeds the supported single-message size');
  const iv=randomBytes(12);
  const cipher=createCipheriv('aes-256-gcm',Buffer.from(key,'hex'),iv);
  writeFileSync(archive,iv,{flag:'wx',mode:0o600});
  await pipeline(createReadStream(file('bundle')),cipher,createWriteStream(archive,{flags:'a'}));
  appendFileSync(archive,cipher.getAuthTag());
}
async function unpack(){
  const fd=openSync(archive,'r'), size=statSync(archive).size;
  const iv=Buffer.alloc(12),tag=Buffer.alloc(16);
  try{readSync(fd,iv,0,12,0);readSync(fd,tag,0,16,size-16)}finally{closeSync(fd)}
  const cipher=createDecipheriv('aes-256-gcm',Buffer.from(key,'hex'),iv);
  cipher.setAuthTag(tag);
  await pipeline(createReadStream(archive,{start:12,end:size-17}),cipher,createWriteStream(file('bundle'),{mode:0o600}));
  run('tar',['-xf',file('bundle'),'-C',root]);
  run('tar',['-tf',file('objects')],{stdio:'ignore'});
  transfer(['run','--rm','-i','--network','none','postgres:18.7-alpine','pg_restore','-l'],'db',false);
}
function restore(){
  // Never accept a target database or project from the caller.
  const p='folio-dr-'+randomBytes(10).toString('hex');
  const settings='.env.'+p;
  const config=drillSettings(settingsOf(file('settings')));
  writeFileSync(settings,[...config,'FOLIO_PORT=18089','FOLIO_INBOX_PORT=28089','DMS_PUBLIC_ORIGIN=http://127.0.0.1:18089',
    'DMS_SMTP_HOST=mailpit','DMS_MAIL_FROM=dr@example.invalid'].join('\n')+'\n',{mode:0o600,flag:'wx'});
  const args=dc(p,settings);
  console.log('Isolated project',p,'settings',settings);
  docker([...args,'up','-d','--wait','postgres','redis','mailpit']);
  if(sql(p,'SELECT count(*) FROM pg_catalog.pg_tables WHERE schemaname IN (\'dms\',\'dms_migrations\');')!=='0')
    throw Error('Restore requires empty schemas');
  transfer(db(p,'pg_restore -U "$POSTGRES_USER" -d dms --exit-on-error --clean --if-exists --single-transaction'),'db',false);
  // Invalidate copied authority before starting even a loopback HTTP server.
  // The authenticated backup and the original database are never modified.
  sql(p,`BEGIN;
    UPDATE dms.auth_sessions SET revoked_at=now(),revoke_reason='REPLACED' WHERE revoked_at IS NULL;
    UPDATE dms.account_links SET token_hash=NULL,expires_at=NULL,deliver_after=NULL;
    UPDATE dms.organization_invitations SET closed_at=now() WHERE closed_at IS NULL;
    UPDATE dms.share_links SET revoked_at=now(),password_hash=NULL WHERE revoked_at IS NULL;
    COMMIT;`);
  transfer([...volume(p,false),'sh','-ec','cd /payload; tar -xf -; chown 10001:10001 .'],'objects',false);
  checkFiles(p);
  if(sql(p,"SELECT count(*) FROM dms.stored_content WHERE provider='S3' AND refs>0;")!=='0'){
    appendFileSync(settings,'DMS_MINIO_PASSWORD='+randomBytes(32).toString('hex')+'\n');
    args.push('-f','compose.demo-minio.yaml');
    docker([...args,'up','-d','--build','--wait','minio']);
    objectCopy(p,settings,true);
  }
  docker([...args,'up','-d','--build','--wait','--wait-timeout','200']);
}
try{
  if(mode.startsWith('save'))await save();
  else{
    await unpack();
    if(mode==='restore')restore();
    if(mode==='settings'){
      const name='.env.recovered-'+randomBytes(10).toString('hex');
      writeFileSync(name,readFileSync(file('settings')),{mode:0o600,flag:'wx'});
      console.log('Recovered private settings in', name);
    }
  }
  console.log(mode+' complete');
}finally{rmSync(root,{recursive:true,force:true})}
