// Local-only fixture. No production startup hook and no direct database writes.
import {randomUUID} from 'node:crypto';
import {writeFileSync, readFileSync} from 'node:fs';
import {setTimeout as pause} from 'node:timers/promises';
const mode=process.argv[2];
const origin='http://127.0.0.1:'+(['verify','mixed'].includes(mode)?'18089':'18088');
const inbox='http://127.0.0.1:28088/api/v1';
const path='.env.demo-users';
async function post(action,body) {
  const res=await fetch(origin+'/api/v1/auth/csrf');
  const cookie=res.headers.get('set-cookie').split(';')[0];
  const response=await fetch(origin+'/api/v1/auth/'+action,{method:'POST',headers:{
    Cookie:cookie,'X-CSRF-TOKEN':(await res.json()).token,'Content-Type':'application/json'
  },body:JSON.stringify(body)});
  if(!response.ok) throw Error(action+' '+response.status);
  if(action==='login')return (await response.json()).accessToken;
}
async function signup(label) {
  const user={email:label+'-'+randomUUID().slice(0,8)+'@example.test',password:randomUUID()};
  await post('register',user);
  for(let i=0;i<40;i++){
    await pause(500);
    const {messages}=await (await fetch(inbox+'/search?query=to:'+user.email)).json();
    if(!messages.length)continue;
    const {Text}=await (await fetch(inbox+'/message/'+messages[0].ID)).json();
    const token=Text.split(origin+'/verify-email#')[1]?.slice(0,43);
    if(!token)throw Error('Unexpected demo mail origin');
    await post('verification/confirm',{token,password:user.password});
    return user;
  }
  throw Error('Verification email timeout');
}
function api(access){
  return async (url,method='GET',body)=>{
    const file=body instanceof FormData;
    const headers={Authorization:'Bearer '+access};
    if(file)headers['Idempotency-Key']=randomUUID();
    else if(body)headers['Content-Type']='application/json';
    const r=await fetch(origin+'/api/v1'+url,{headers,method,body:file?body:JSON.stringify(body)});
    if(!r.ok)throw Error(method+' '+url.split('/').at(-1)+' '+r.status);
    if(url.endsWith('/content'))return r.text();
    if(r.status!==204)return r.json();
  };
}
const text='Aurora field survey, July. Synthetic training data.\n';
if(mode==='seed'){
  const owner=await signup('maya'),peer=await signup('leo');
  const a=api(await post('login',owner)), p=api(await post('login',peer));
  const org='/organizations/'+(await a('/organizations','POST',{name:'Aurora Research'})).id;
  await a('/organizations','POST',{name:'Juniper Studio'});
  const invite=await a(org+'/invitations','POST',{email:peer.email});
  await p('/organizations/invitations/accept','POST',{token:invite.token});
  const member=(await p('/auth/me')).id;
  const dep=org+'/departments/'+(await a(org+'/departments','POST',{name:'Research'})).id;
  const team=(await a(dep+'/teams','POST',{name:'Field team'})).id;
  for(const unit of [dep,dep+'/teams/'+team])await a(unit+'/members/'+member,'PUT',{active:true});
  const folder=(await a(org+'/folders','POST',{name:'Field studies'})).id;
  await a(org+'/folders/'+folder+'/permissions/TEAM/'+team,'PUT',{permissions:['READ']});
  const upload=async (name,body=text,url=org+'/documents')=>{
    const form=new FormData();
    form.append('file',new Blob([body],{type:'text/plain'}),name);
    return (await a(url,'POST',form)).id;
  };
  const doc=org+'/documents/'+await upload('Survey.txt',text,org+'/documents?folder='+folder);
  await upload('Survey update.txt',text+'Draft update.',doc+'/versions');
  const first=(await a(doc+'/versions')).items.at(-1);
  await a(doc+'/versions/'+first.id+'/restore','POST');
  const copy=org+'/documents/'+await upload('Expedition summary.txt');
  await a(copy+'/governance','PUT',{tags:['fieldwork'],classification:'INTERNAL'});
  await a(copy+'/permissions/USER/'+member,'PUT',{permissions:['READ'],allowDownload:false,
    expiresAt:new Date(Date.now()+86400000).toISOString()});
  await upload('Research brief.txt','Proposed sampling dates.');
  await upload('Equipment checklist.txt','Notebook, compass, maps.');
  await a(org+'/documents/'+await upload('Old itinerary.txt','Previous trip.'),'DELETE');
  writeFileSync(path,JSON.stringify({org,doc,owner,peer}),{mode:0o600});
  console.log('Demo created. Local sign-ins are in '+path);
}else if(mode==='append'){
  const {org,owner}=JSON.parse(readFileSync(path));
  const a=api(await post('login',owner));
  const data=new FormData();
  data.append('file',new Blob(['Cloud adapter exercise.'],{type:'text/plain'}),'Adapter sample.txt');
  const item=await a(org+'/documents','POST',data);
  writeFileSync('.env.demo-extra',item.id,{mode:0o600});
}else if(mode==='verify'||mode==='check'||mode==='mixed'){
  const {owner,peer,doc,org}=JSON.parse(readFileSync(path));
  for(const user of [owner,peer]){
    const call=api(await post('login',user));
    if(await call(doc+'/content')!==text || (await call(doc+'/versions')).items.length!==3)
      throw Error('Restored content or history mismatch');
    if(!(await call(org+'/documents?q=Survey')).items.length)throw Error('Search failed');
  }
  if(mode==='mixed'){
    const a=api(await post('login',owner));
    if(await a(org+'/documents/'+readFileSync('.env.demo-extra','utf8')+'/content')!=='Cloud adapter exercise.')
      throw Error('Mixed storage recovery failed');
  }
  console.log('Two logins, inherited access, search, restored bytes and history verified');
}else throw Error('Use seed, check or verify');
