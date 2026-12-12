param([Parameter(Mandatory)][string]$JavaHome, [switch]$Offline)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Set-Location -LiteralPath $root

function Assert-GitSuccess {
    if ($LASTEXITCODE -ne 0) { throw 'Git command failed.' }
}

$branch = git branch --show-current
Assert-GitSuccess
if ($branch -ne 'main') { throw 'Publish from main.' }
$changes = git status --porcelain
Assert-GitSuccess
if ($changes) { throw 'Commit your changes before publishing.' }
$remote = git remote get-url origin
Assert-GitSuccess
if ($remote -notin 'https://github.com/sanmeetsharma/Rentals.git', 'https://github.com/sanmeetsharma/Rentals') {
    throw 'origin must point to sanmeetsharma/Rentals.'
}
$commit = git rev-parse HEAD
Assert-GitSuccess
$match = Select-String -LiteralPath 'app/build.gradle' -Pattern "^\s*versionName\s+'([0-9]+\.[0-9]+\.[0-9]+)'\s*$"
if (-not $match) { throw 'Set versionName to a three-part version before releasing.' }
$version = $match.Matches[0].Groups[1].Value
$tag = "v$version"

$credential = "protocol=https`nhost=github.com`npath=sanmeetsharma/Rentals.git`n`n" | git credential fill
Assert-GitSuccess
$token = ($credential | Where-Object { $_ -like 'password=*' }) -replace '^password=', ''
if (-not $token) { throw 'Git Credential Manager has no GitHub credential.' }
$headers = @{ Authorization = "Bearer $token"; Accept = 'application/vnd.github+json'; 'X-GitHub-Api-Version' = '2022-11-28' }
$api = 'https://api.github.com/repos/sanmeetsharma/Rentals'
$repository = Invoke-RestMethod -Uri $api -Headers $headers
if (-not $repository.private -or -not $repository.permissions.push) {
    throw 'The target must be a private writable repository.'
}
$existing = Invoke-RestMethod -Uri "$api/releases/tags/$tag" -Headers $headers -SkipHttpErrorCheck -StatusCodeVariable status
if ($status -ne 404) {
    if ($status -eq 200) { throw "$tag already exists. Increment the version before publishing again." }
    throw 'Could not check the existing release.'
}

$signingDirectory = Join-Path $env:LOCALAPPDATA 'RentalsSigning'
$env:JAVA_HOME = $JavaHome
$env:RENTALS_SIGNING_STORE = Join-Path $signingDirectory 'rentals.p12'
$secret = Join-Path $signingDirectory 'password.xml'
if (-not (Test-Path -LiteralPath $env:RENTALS_SIGNING_STORE) -or -not (Test-Path -LiteralPath $secret)) {
    throw 'The original Rentals release signing files are required.'
}
try {
    $env:RENTALS_SIGNING_PASSWORD = [System.Net.NetworkCredential]::new('', (Import-Clixml -LiteralPath $secret)).Password
    $gradle = @(':app:assembleRelease')
    if ($Offline) { $gradle += '--offline' }
    & .\gradlew.bat @gradle
    if ($LASTEXITCODE -ne 0) { throw 'Release build failed.' }
} finally {
    Remove-Item Env:RENTALS_SIGNING_PASSWORD -ErrorAction SilentlyContinue
    Remove-Item Env:RENTALS_SIGNING_STORE -ErrorAction SilentlyContinue
}
$apk = Join-Path $root 'app/build/outputs/apk/release/app-release.apk'
if (-not (Test-Path -LiteralPath $apk)) { throw 'The signed release APK was not produced.' }

git push origin HEAD:main
Assert-GitSuccess
$drafts = Invoke-RestMethod -Uri "$api/releases?per_page=100" -Headers $headers
$draft = $drafts | Where-Object { $_.draft -and $_.tag_name -eq $tag } | Select-Object -First 1
if ($draft -and $draft.target_commitish -ne $commit) { throw 'An existing draft targets a different commit.' }
if (-not $draft) {
    $request = @{ tag_name = $tag; target_commitish = $commit; name = "Rentals $version"; draft = $true } | ConvertTo-Json
    $draft = Invoke-RestMethod -Uri "$api/releases" -Headers $headers -Method Post -ContentType 'application/json' -Body $request
}

$asset = $draft.assets | Where-Object name -eq 'Rentals.apk' | Select-Object -First 1
$sha = "sha256:$((Get-FileHash -LiteralPath $apk -Algorithm SHA256).Hash.ToLowerInvariant())"
if ($asset -and $asset.digest -ne $sha) {
    throw 'The draft contains a different APK. Review the draft before proceeding.'
}
if (-not $asset) {
    $upload = $draft.upload_url -replace '\{.*$', ''
    if ($upload -notlike 'https://uploads.github.com/repos/sanmeetsharma/Rentals/releases/*') { throw 'Unexpected upload URL.' }
    $asset = Invoke-RestMethod -Uri "$($upload)?name=Rentals.apk" -Headers $headers -Method Post -ContentType 'application/vnd.android.package-archive' -InFile $apk
}
if ($asset.digest -ne $sha) { throw 'GitHub did not report the expected APK checksum.' }

$published = Invoke-RestMethod -Uri "$api/releases/$($draft.id)" -Headers $headers -Method Patch -ContentType 'application/json' -Body '{"draft":false,"make_latest":"true"}'
if ($published.draft) { throw 'GitHub did not publish the draft.' }
Write-Output $published.html_url
