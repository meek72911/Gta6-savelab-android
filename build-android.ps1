param(
    [string]$SdkRoot = $env:ANDROID_HOME,
    [string]$JavaRoot = $env:JAVA_HOME
)

$ErrorActionPreference = 'Stop'
if (!$SdkRoot) { $SdkRoot = Join-Path $env:LOCALAPPDATA 'Android/Sdk' }
if (!$JavaRoot) { $JavaRoot = Join-Path $env:ProgramFiles 'Android/Android Studio/jbr' }

$root = $PSScriptRoot
$tools = Join-Path $SdkRoot 'build-tools/36.0.0'
$platform = Join-Path $SdkRoot 'platforms/android-35/android.jar'
$env:JAVA_HOME = $JavaRoot
$env:Path = "$(Join-Path $JavaRoot 'bin');$env:Path"

function Invoke-Checked([string]$Tool, [string[]]$Arguments) {
    & $Tool @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Tool failed ($LASTEXITCODE)" }
}

$build = Join-Path $root 'build'
$intermediate = Join-Path $build ('package-' + [guid]::NewGuid().ToString('N'))
$classes = Join-Path $intermediate 'classes'
$dex = Join-Path $intermediate 'dex'
New-Item -ItemType Directory -Path $classes,$dex -Force | Out-Null

$manifest = Join-Path $root 'app/src/main/AndroidManifest.xml'
$java = @(Get-ChildItem (Join-Path $root 'app/src/main/java') -Recurse -Filter '*.java' |
    Select-Object -ExpandProperty FullName)
$jar = Join-Path $intermediate 'classes.jar'
$resources = Join-Path $intermediate 'resources.apk'
$aligned = Join-Path $intermediate 'aligned.apk'
$apk = Join-Path $build 'SaveLab-Android-0.5.0-debug.apk'
$assets = Join-Path $root 'app/src/main/assets'

Invoke-Checked (Join-Path $JavaRoot 'bin/javac.exe') (
    @('--release','8','-encoding','UTF-8','-classpath',$platform,'-d',$classes) + $java)
Invoke-Checked (Join-Path $JavaRoot 'bin/jar.exe') @('cf',$jar,'-C',$classes,'.')
Invoke-Checked (Join-Path $tools 'd8.bat') @('--min-api','28','--lib',$platform,'--output',$dex,$jar)
Invoke-Checked (Join-Path $tools 'aapt2.exe') @('link','-I',$platform,'--manifest',$manifest,'-A',$assets,'-o',$resources)
Invoke-Checked (Join-Path $JavaRoot 'bin/jar.exe') @('uf',$resources,'-C',$dex,'classes.dex')
Invoke-Checked (Join-Path $tools 'zipalign.exe') @('-f','4',$resources,$aligned)

$key = Join-Path $build 'debug.keystore'
if (!(Test-Path -LiteralPath $key)) {
    Invoke-Checked (Join-Path $JavaRoot 'bin/keytool.exe') @('-genkeypair','-keystore',$key,
        '-storepass','android','-keypass','android','-alias','androiddebugkey',
        '-dname','CN=Android Debug','-keyalg','RSA','-keysize','2048','-validity','10000')
}
Invoke-Checked (Join-Path $tools 'apksigner.bat') @('sign','--ks',$key,'--ks-key-alias','androiddebugkey',
    '--ks-pass','pass:android','--key-pass','pass:android','--out',$apk,$aligned)
Invoke-Checked (Join-Path $tools 'apksigner.bat') @('verify','--verbose',$apk)
Get-Item -LiteralPath $apk | Select-Object FullName,Length
