import { randomBytes } from 'node:crypto';
import { writeFileSync } from 'node:fs';

const demo = process.argv[2] === 'demo';
if (!demo && process.argv[2] !== 'prod') throw Error('Choose prod or demo');
const vars = {
  DMS_DB_USER:'folio_app', DMS_MIGRATION_USER:'folio_migrator',
  DMS_PUBLIC_ORIGIN:demo?'http://127.0.0.1:18088':'https://replace.invalid',
  DMS_SMTP_HOST:demo?'mailpit':'replace.invalid', DMS_SMTP_USER:'', DMS_SMTP_PASSWORD:'',
  DMS_MAIL_FROM:'folio@example.invalid', FOLIO_PORT:18088,FOLIO_INBOX_PORT:28088
};
for(const key of ['DB_PASSWORD','MIGRATION_PASSWORD','REDIS_PASSWORD','JWT_SIGNING_KEY','MANAGEMENT_TOKEN','MINIO_PASSWORD']){
  vars['DMS_'+key] = randomBytes(36).toString('hex');
}
writeFileSync('.env.'+process.argv[2], Object.entries(vars).map(x=>x.join('=')).join('\n')+'\n',{flag:'wx',mode:0o600});
