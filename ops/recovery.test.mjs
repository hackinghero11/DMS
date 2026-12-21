import {test} from 'node:test';
import assert from 'node:assert/strict';
import {randomBytes} from 'node:crypto';
import {drillSettings, verifySettings} from './recovery-config.mjs';

const fresh = () => randomBytes(36).toString('hex');
const settings = {
  DMS_DB_USER:'app', DMS_MIGRATION_USER:'migrator', DMS_DB_PASSWORD:fresh(),
  DMS_MIGRATION_PASSWORD:fresh(), DMS_PUBLIC_ORIGIN:'https://example.invalid',
  DMS_MANAGEMENT_TOKEN:fresh(), DMS_REDIS_PASSWORD:fresh(), DMS_JWT_SIGNING_KEY:fresh(),
  DMS_SMTP_PASSWORD:fresh(), AWS_ACCESS_KEY_ID:fresh(), AWS_SECRET_ACCESS_KEY:fresh()
};
const source = {...settings, DMS_DB_URL:'jdbc:postgresql://postgres:5432/dms'};
const postgres = {POSTGRES_DB:'dms',POSTGRES_USER:'migrator'};

test('preflight refuses missing or unrelated settings without exposing values', () => {
  verifySettings(source,postgres,settings,'save');
  for(const key of ['DMS_DB_USER','DMS_MIGRATION_USER','DMS_DB_PASSWORD','DMS_JWT_SIGNING_KEY','DMS_PUBLIC_ORIGIN']){
    assert.throws(() => verifySettings(source,postgres,{...settings,[key]:fresh()},'save'),
      {message:'Settings do not match the release project'});
  }
  assert.throws(() => verifySettings(source,{},settings,'save'),/do not match/);
});

test('remote backups require the running bucket, endpoint and region', () => {
  const storage = {DMS_S3_ENABLED:'true',DMS_S3_BUCKET:'demo',DMS_S3_ENDPOINT:'https://example.invalid',AWS_REGION:'auto'};
  const check = changes => verifySettings({...source,...storage},postgres,{...settings,...storage,...changes},'save-s3');
  check({});
  assert.throws(() => check({AWS_ACCESS_KEY_ID:''}),/Explicit backup credentials/);
  for(const key of ['DMS_S3_ENDPOINT','AWS_REGION','DMS_S3_BUCKET']){
    assert.throws(() => check({[key]:'different'}),/Storage settings/);
  }
  assert.throws(() => check({DMS_DEMO_BUCKET_INIT:'true'}),/Storage settings/);
});

test('a role that cannot be written to the drill settings fails before shutdown', () => {
  const bad = {DMS_DB_USER:'unsupported role'};
  assert.throws(() => verifySettings({...source,...bad},postgres,{...settings,...bad},'save'),/role names/);
});

test('a drill retains role names, generates independent credentials and pauses cleanup', () => {
  const config = () => Object.fromEntries(drillSettings(settings).map(pair => pair.split('=')));
  const a = config(), b = config();
  assert.equal(a.DMS_DB_USER,settings.DMS_DB_USER);
  assert.equal(a.DMS_MIGRATION_USER,settings.DMS_MIGRATION_USER);
  assert.equal(a.DMS_STORAGE_CLEANUP_ENABLED,'false');
  for(const key of ['DMS_DB_PASSWORD','DMS_MIGRATION_PASSWORD','DMS_JWT_SIGNING_KEY','DMS_REDIS_PASSWORD','DMS_MANAGEMENT_TOKEN']){
    assert.ok(a[key] && a[key] !== settings[key] && a[key] !== b[key]);
  }
  for(const key of ['DMS_SMTP_PASSWORD','AWS_SECRET_ACCESS_KEY','DMS_PUBLIC_ORIGIN'])assert.ok(!(key in a));
});
