import {randomBytes} from 'node:crypto';

function roleSettings(source){
  return ['DMS_DB_USER','DMS_MIGRATION_USER'].map(k=>{
    if(!/^[A-Za-z_][A-Za-z0-9_.-]{0,62}$/.test(source[k]||''))throw Error('Expected simple database role names');
    return k+'='+source[k];
  });
}

export function verifySettings(source,pg,settings,mode){
  const required=['DMS_DB_USER','DMS_DB_PASSWORD','DMS_MIGRATION_USER','DMS_MIGRATION_PASSWORD',
    'DMS_JWT_SIGNING_KEY','DMS_MANAGEMENT_TOKEN','DMS_REDIS_PASSWORD','DMS_PUBLIC_ORIGIN'];
  if(required.some(k=>!settings[k] || settings[k]!==source[k]) ||
      pg.POSTGRES_USER!==settings.DMS_MIGRATION_USER || pg.POSTGRES_DB!=='dms' ||
      source.DMS_DB_URL!=='jdbc:postgresql://postgres:5432/dms')
    throw Error('Settings do not match the release project');
  roleSettings(settings);
  if(mode==='save-s3'){
    const demo=settings.DMS_DEMO_BUCKET_INIT==='true';
    const bucket=demo?'folio-demo':settings.DMS_S3_BUCKET;
    const endpoint=demo?'http://minio:9000':settings.DMS_S3_ENDPOINT||'';
    if(source.DMS_S3_ENABLED!=='true' || !bucket || source.DMS_S3_BUCKET!==bucket ||
        source.DMS_S3_ENDPOINT!==endpoint || source.AWS_REGION!==(demo?'us-east-1':settings.AWS_REGION||'us-east-1') ||
        (demo && source.AWS_SECRET_ACCESS_KEY!==settings.DMS_MINIO_PASSWORD))
      throw Error('Storage settings do not match the release project');
    if(!demo && (!settings.AWS_ACCESS_KEY_ID || !settings.AWS_SECRET_ACCESS_KEY))
      throw Error('Explicit backup credentials required');
  }
}

export function drillSettings(source){
  // pg_restore needs the same role names. The rehearsal must have its own credentials.
  const config=roleSettings(source);
  for(const key of ['DB_PASSWORD','MIGRATION_PASSWORD','REDIS_PASSWORD','MANAGEMENT_TOKEN','JWT_SIGNING_KEY']){
    config.push('DMS_'+key+'='+randomBytes(36).toString('hex'));
  }
  config.push('DMS_STORAGE_CLEANUP_ENABLED=false');
  return config;
}
