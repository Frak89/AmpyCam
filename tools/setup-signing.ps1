# Run on the owner's Windows PC. Requires JDK (keytool), GitHub CLI (gh auth login).
# Creates a private key OUTSIDE the repo, uploads encrypted GitHub Actions secrets and a public certificate pin.
$ErrorActionPreference = 'Stop'
$repo = 'Frak89/AmpyCam'
$dir = Join-Path $env:USERPROFILE '.ampycam-signing'
$key = Join-Path $dir 'ampycam2.p12'
$cert = Join-Path $dir 'ampycam2.der'
$alias = 'ampycam2'
foreach ($cmd in @('gh','keytool')) { if (-not (Get-Command $cmd -ErrorAction SilentlyContinue)) { throw "$cmd missing; install GitHub CLI / JDK first" } }
gh auth status
if ($LASTEXITCODE -ne 0) { throw 'Run gh auth login first' }
$existing = gh secret list --repo $repo --json name | ConvertFrom-Json
if ($LASTEXITCODE -ne 0) { throw 'Cannot list Actions secrets; repository owner access needed' }
if ($existing.name -contains 'AMPYCAM_KEYSTORE_B64') { throw 'Signing secret already exists. Do not rotate or overwrite it.' }
New-Item -ItemType Directory -Force $dir | Out-Null
if (Test-Path $key) { throw "Existing key at $key. Keep it safe. Do not overwrite it; configure its existing credentials manually." }
$secure = Read-Host 'Choose a strong keystore password (minimum 12 characters); save it securely' -AsSecureString
$ptr = [Runtime.InteropServices.Marshal]::SecureStringToBSTR($secure)
try {
  $env:AMPY_KEY_PASS = [Runtime.InteropServices.Marshal]::PtrToStringBSTR($ptr)
  if ($env:AMPY_KEY_PASS.Length -lt 12) { throw 'Password too short' }
  keytool -genkeypair -keystore $key -storetype PKCS12 -storepass:env AMPY_KEY_PASS -keypass:env AMPY_KEY_PASS -alias $alias -keyalg RSA -keysize 3072 -validity 36500 -dname 'CN=AmpyCam2'
  if ($LASTEXITCODE -ne 0) { throw 'Key generation failed' }
  keytool -exportcert -alias $alias -keystore $key -storepass:env AMPY_KEY_PASS -file $cert
  if ($LASTEXITCODE -ne 0) { throw 'Certificate export failed' }
  $fingerprint = (Get-FileHash -Path $cert -Algorithm SHA256).Hash.ToLowerInvariant()
  function Set-RepoSecret([string]$name,[string]$value) {
    $value | gh secret set $name --repo $repo
    if ($LASTEXITCODE -ne 0) { throw "Cannot set $name" }
  }
  Set-RepoSecret 'AMPYCAM_STORE_PASSWORD' $env:AMPY_KEY_PASS
  Set-RepoSecret 'AMPYCAM_KEY_PASSWORD' $env:AMPY_KEY_PASS
  Set-RepoSecret 'AMPYCAM_KEY_ALIAS' $alias
  gh variable set AMPYCAM_SIGNER_SHA256 --repo $repo --body $fingerprint
  if ($LASTEXITCODE -ne 0) { throw 'Cannot set certificate pin' }
  Set-RepoSecret 'AMPYCAM_KEYSTORE_B64' ([Convert]::ToBase64String([IO.File]::ReadAllBytes($key)))
  Write-Host "Permanent signing configured. Backup the private keystore securely: $key"
  Write-Host "Public certificate SHA256: $fingerprint"
  gh workflow run android-apk.yml --repo $repo --ref ampycam2
  if ($LASTEXITCODE -ne 0) { Write-Host 'Start the workflow manually from GitHub Actions (ampycam2 branch).' }
} finally {
  Remove-Item Env:AMPY_KEY_PASS -ErrorAction SilentlyContinue
  [Runtime.InteropServices.Marshal]::ZeroFreeBSTR($ptr)
}
