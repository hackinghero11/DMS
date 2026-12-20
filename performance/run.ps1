# PowerShell 7, disposable folio-s7 Compose project only. Never point at production.
$ErrorActionPreference='Stop'
$base='http://127.0.0.1:18086/api/v1'
function Invoke-FixtureSql([string]$Query) {
    $Query | docker exec -i folio-s7-postgres-1 sh -ec 'psql -X -qAt -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d "$POSTGRES_DB"'
    if ($LASTEXITCODE) {throw 'Fixture SQL failed'}
}
if ((docker port folio-s7-backend-1 8080/tcp) -ne '127.0.0.1:18086') {throw 'Check isolated stack'}
$address=([guid]::NewGuid().ToString())+'@example.test'
$credentials=@{email=$address;password=[guid]::NewGuid().ToString()} | ConvertTo-Json
$csrf=Invoke-RestMethod "$base/auth/csrf" -SessionVariable jar
$auth=@{WebSession=$jar;Method='Post';ContentType='application/json';Body=$credentials;Headers=@{'X-CSRF-TOKEN'=$csrf.token}}
Invoke-RestMethod "$base/auth/register" @auth | Out-Null
$user=Invoke-FixtureSql "UPDATE dms.users SET email_verified_at=now() WHERE email='$address' RETURNING id;"
$jwt=(Invoke-RestMethod "$base/auth/login" @auth).accessToken
$headers=@{Authorization="Bearer $jwt"}
$org=(Invoke-RestMethod "$base/organizations" -Method Post -ContentType application/json -Headers $headers -Body '{"name":"Benchmark"}').id
Invoke-FixtureSql "INSERT INTO dms.folders(organization_id,owner_id,id,name) SELECT '$org','$user',gen_random_uuid(),'bench'||i FROM generate_series(1,1000) i;"
$tmp=Join-Path ([IO.Path]::GetTempPath()) ("report-"+[guid]::NewGuid()+".txt")
try {
    [IO.File]::WriteAllText($tmp,('x'*65536))
    1..20 | ForEach-Object {
        $id=(Invoke-RestMethod "$base/organizations/$org/documents" -Method Post -Headers $headers -Form @{file=Get-Item $tmp}).id
    }
} finally {Remove-Item -LiteralPath $tmp}
Invoke-FixtureSql 'ANALYZE dms.folders; ANALYZE dms.documents; ANALYZE dms.document_versions;'
$uri="$base/organizations/$org/documents"
1..20 | ForEach-Object {
    Invoke-RestMethod "$uri/$id" -Headers $headers | Out-Null
    Invoke-RestMethod "$uri`?limit=10&offset=5" -Headers $headers | Out-Null
    Invoke-RestMethod "$uri`?q=report&limit=10" -Headers $headers | Out-Null
}
Invoke-FixtureSql "EXPLAIN (ANALYZE,BUFFERS) SELECT id,filename FROM dms.visible_documents('$org','$user') WHERE id='$id';" |
    Where-Object {$_ -match 'Execution Time|Planning Time|Seq Scan on folders|Recursive Union|Index .* on document_versions'} |
    ForEach-Object {$_ -replace '[0-9a-f-]{36}','UUID'}
$fixture=@{access=$jwt;org=$org;id=$id} | ConvertTo-Json -Compress
$sample=Start-Job {
    1..10 | ForEach-Object {
        docker stats --no-stream --format '{{.Name}} {{.CPUPerc}} {{.MemUsage}}' folio-s7-backend-1 folio-s7-postgres-1
    }
}
try {
    # Supply ephemeral credentials on stdin, never as command-line arguments.
    ((Get-Content "$PSScriptRoot/workload.js" -Raw)+"`nconst fixture=$fixture;") |
        docker run --rm -i --network folio-s7_default grafana/k6:1.4.2 run --quiet --no-usage-report -
    if ($LASTEXITCODE) {throw 'k6 failed'}
} finally {
    Stop-Job $sample
    Receive-Job $sample
    Remove-Job $sample
}
# Do not include asynchronous consolidation or the reader grace period in latency.
if ((Invoke-FixtureSql "SELECT to_regclass('dms.stored_content') IS NOT NULL;") -eq 't') {
    $deadline=[datetime]::UtcNow.AddMinutes(2)
    do {
        $pending=Invoke-FixtureSql "SELECT count(*) FROM dms.stored_content WHERE organization_id='$org' AND state IN ('PENDING','RETIRED');"
        if ($pending -eq '0') {break}
        if ([datetime]::UtcNow -gt $deadline) {throw 'Content jobs did not converge'}
        Start-Sleep -Seconds 2
    } while ($true)
    $intact=Invoke-FixtureSql @"
SELECT count(*)=2 AND sum(refs)=52 AND sum(size_bytes)=131072 AND
       bool_and(refs=(SELECT count(*) FROM dms.documents d WHERE d.organization_id=c.organization_id
                 AND d.storage_provider=c.provider AND d.content_key=c.object_key))
FROM dms.stored_content c WHERE organization_id='$org' AND state='CANONICAL';
"@
    if ($intact -ne 't') {throw 'Unexpected canonical object or reference counts'}
    $download=Join-Path ([IO.Path]::GetTempPath()) ([guid]::NewGuid().ToString())
    try {
        Invoke-WebRequest "$uri/$id/content" -Headers $headers -OutFile $download
        if ([IO.File]::ReadAllText($download) -cne ('x'*65536)) {throw 'Content changed after consolidation'}
    } finally {
        if (Test-Path -LiteralPath $download) {Remove-Item -LiteralPath $download}
    }
}
Invoke-FixtureSql "SELECT count(*) AS documents,count(DISTINCT coalesce(to_jsonb(d)->>'content_key',storage_key::text)) AS payloads FROM dms.documents d WHERE organization_id='$org' AND status='AVAILABLE';"
docker exec folio-s7-backend-1 sh -c 'find /var/lib/dms -type f | wc -l'
