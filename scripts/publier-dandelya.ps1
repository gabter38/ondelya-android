# Publie l'APK déjà compilé (gradlew :androidApp:assembleRelease) sous la version de
# gradle.properties. Les applications installées le prennent à leur prochain lancement.
$ErrorActionPreference = 'Stop'
Set-Location (Split-Path $PSScriptRoot)
$version = (Select-String -Path gradle.properties -Pattern '^appVersion=(.+)$').Matches[0].Groups[1].Value
$out = 'androidApp\build\outputs\apk\release'
Copy-Item "$out\androidApp-release.apk" "$out\Dandelya.apk" -Force
gh release create "v$version" "$out\Dandelya.apk" --repo sdqnqsldhjoqsndjbqsijdbnqsjhdb/dandelya-android --title "Dandelya $version" --notes "Dandelya pour Android $version" --target (git rev-parse HEAD)
if ($LASTEXITCODE -ne 0) { throw 'la publication a échoué' }