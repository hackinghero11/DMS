import http from 'k6/http';
import { Trend, Rate, Counter } from 'k6/metrics';

const operations = ['listing','search','metadata','upload','download'];
const latency = operations.map(name => new Trend(name, true));
const failures = new Rate('invalid_response');
const requests = new Counter('operations');
export const options = {
  scenarios: { mixed: {executor:'per-vu-iterations', vus:4, iterations:100, maxDuration:'3m'} },
  summaryTrendStats: ['med','p(95)','p(99)'],
  thresholds: {
    invalid_response: ['rate==0'],
    http_req_failed: ['rate==0'],
    operations: ['count==1332']
  },
  systemTags: ['method','status','name','scenario']
};

export default function () {
  const base = 'http://backend:8080/api/v1/organizations/'+fixture.org+'/documents';
  const params = { headers:{ Authorization:'Bearer '+fixture.access } };
  const measure = (i,res,valid) => {
    latency[i].add(res.timings.duration);
    failures.add(res.status !== (i===3 ? 201 : 200) || !valid);
    requests.add(1);
  };
  let r = http.get(base+'?limit=10&offset=5',params);
  measure(0,r,r.status===200 && r.json('items').length===10);
  r = http.get(base+'?q=report&limit=10',params);
  measure(1,r,r.status===200 && r.json('items').length===10);
  r = http.get(base+'/'+fixture.id,params);
  measure(2,r,r.status===200 && r.json('id')===fixture.id);
  if (__ITER%13===0) {
    r = http.post(base,{file:http.file('z'.repeat(65536),'copy.txt','text/plain')},params);
    measure(3,r,r.status===201 && r.json('sizeBytes')===65536);
  }
  if (__ITER%4===0) {
    r = http.get(base+'/'+fixture.id+'/content',params);
    measure(4,r,r.body==='x'.repeat(65536));
  }
}

export function handleSummary(data) {
  const result = {};
  for (const name of [...operations,'operations','invalid_response','http_req_failed'])
    result[name] = data.metrics[name]?.values;
  return {stdout: JSON.stringify(result)+'\n'};
}
