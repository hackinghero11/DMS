import http from 'k6/http';
import {Trend, Rate, Counter} from 'k6/metrics';
const names=['folder','listing','filename','filter','metadata','upload','download'];
const times=names.map(n=>new Trend(n,true));
const errors=new Rate('invalid');
const completed=new Counter('completed');
const workers=Number(__ENV.WORKERS);
export const options={scenarios:{release:{executor:'per-vu-iterations',vus:workers,iterations:40}},summaryTrendStats:['med','p(95)','p(99)'],
  systemTags:['method','status'], thresholds:{invalid:['rate==0'],http_req_failed:['rate==0'],completed:['count=='+workers*214]}};
export default function(){
  const root='http://web:8080/api/v1'+fixture.org;
  const read={headers:{Authorization:'Bearer '+fixture.reader}};
  const write={headers:{Authorization:'Bearer '+fixture.writer}};
  function measure(i,r,valid){
    times[i].add(r.timings.duration);
    errors.add(!valid);completed.add(1);
  }
  const doc=root+'/documents';
  for(const [i,url] of [root+'/folders',doc+'?folder='+fixture.folder,doc+'?q=Survey',doc+'?classification=INTERNAL'].entries()){
    const r=http.get(url,read);
    measure(i,r,r.status===200 && r.json('items').length>0);
  }
  const item=doc+'/'+fixture.id;
  let r=http.get(item,read);
  measure(4,r,r.status===200 && r.json('id')===fixture.id);
  if(__ITER%10===0){
    r=http.post(doc+'?folder='+fixture.folder,{file:http.file('p'.repeat(65536),'Sample.txt','text/plain')},write);
    measure(5,r,r.status===201 && r.json('sizeBytes')===65536);
  }
  if(__ITER%4===0){
    r=http.get(item+'/content',read);
    measure(6,r,r.status===200 && r.body===fixture.body);
  }
}
export function handleSummary(data){
  const result={};
  for(const k of [...names,'invalid','completed','http_req_failed'])result[k]=data.metrics[k]?.values;
  return {stdout:JSON.stringify(result)+'\n'};
}
