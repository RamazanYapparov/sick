# Releasing sick for Windows

Use one PowerShell 7.4+ session at the repository root on Windows x64.
Have JDK 21, the .NET Framework 4 compiler, Node.js, Git and an authenticated
GitHub CLI (`gh`) available. The [build script](../composeApp/build.gradle.kts)
downloads and checks libVLC. See the [README](../README.md#portable-windows-exe)
for how the portable launcher works.

## 1. Choose the version

```powershell
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
$repo = 'RamazanYapparov/sick'
git remote get-url origin
git fetch origin --tags
git status --short --branch
$previous = gh release view --repo $repo --json tagName --jq .tagName
git log --oneline "${previous}..HEAD"
gh release list --repo $repo --limit 5
```

Check that `origin` points to the intended repository and that `master` is clean,
up to date and contains the intended changes. Review any local commits before
pushing. Use the requested version, or follow the previous releases for a feature
update (for example, 1.3.0 → 1.4.0). Check for an existing tag or draft before
starting a new release.

Set `packageVersion` in `composeApp/build.gradle.kts` to the new number without
the `v`. Check [third-party notices](../THIRD-PARTY-NOTICES.md) if dependencies
changed. Include any necessary notice updates in the source before building.

```powershell
$build = Get-Content composeApp/build.gradle.kts -Raw
if ($build -notmatch 'packageVersion\s*=\s*"(\d+\.\d+\.\d+)"') { throw 'Expected X.Y.Z' }
$version = $Matches[1]
$tag = "v$version"
if (git tag --list $tag) { throw "Tag $tag already exists" }
git diff --check
git diff
```

## 2. Test and build

```powershell
.\gradlew.bat :core:test :server:test :siq:test :composeApp:desktopTest :composeApp:packagePortableExe --console=plain
node --test server/src/test/js/phone.test.cjs
```

Stop on failure. Gradle writes test results to `<module>/build/test-results/`.
Check that the packaged version matches the intended tag.

```powershell
$main = 'composeApp/build/compose/binaries/main'
$app = "$main/app/com.sick/app"
if ((Get-Content "$app/com.sick.cfg") -notcontains "java-options=-Djpackage.app-version=$version") {
    throw 'Packaged version mismatch'
}
```

## 3. Prepare the five release assets

Use a fresh directory under the ignored `build/releases/` tree. Copy the
licences from the app image that went into the executable.

```powershell
$out = (New-Item -ItemType Directory -Path "build/releases/$tag").FullName
Copy-Item "$main/portable/sick.exe" $out
Copy-Item "$app/resources/LICENSE", "$app/resources/THIRD-PARTY-NOTICES.md" $out
Copy-Item "$app/resources/vlc/COPYING.txt" "$out/VLC-COPYING.txt"
$files = 'sick.exe', 'LICENSE', 'THIRD-PARTY-NOTICES.md', 'VLC-COPYING.txt'
$sums = foreach ($name in $files) {
    (Get-FileHash "$out/$name" -Algorithm SHA256).Hash.ToLowerInvariant() + '  ' + $name
}
[IO.File]::WriteAllText("$out/SHA256SUMS.txt", ($sums -join "`n") + "`n", [Text.Encoding]::ASCII)
$assets = $files + 'SHA256SUMS.txt'
$paths = $assets | ForEach-Object { Join-Path $out $_ }
Get-Content "$out/SHA256SUMS.txt"
```

If TCP port 8080 is free, run the staged `sick.exe`. Check the host window,
Shared Display, bundled libVLC initialization in `%LOCALAPPDATA%\sick\logs`,
and a phone joining at the host address. Exercise the changed features and
a Buzz during a Buzz Window. See the [phone protocol](phone-protocol.md)
for connection checks. If a game is running, leave it alone. Record any
skipped checks or tests run separately on another port.

Write `$out/release-notes.md` in English. Use [v1.4.0](https://github.com/RamazanYapparov/sick/releases/tag/v1.4.0)
as an example. Cover user-visible changes since `$previous`, the Windows x64
download with bundled Java and libVLC, licence files, the source tag, the build
command and checks actually performed. Link the full changelog at
`https://github.com/RamazanYapparov/sick/compare/<previous>...<tag>`.
The notes become the release description. Upload only the five files in `$paths`.

**For a local build, stop here.** Copy to the Desktop only when requested (step 6).

## 4. Publish on GitHub

For an authorized release from `master`, review the diff again. The usual
version commit changes only `packageVersion`. Commit any related source or
notice changes before this step. If build inputs changed, rebuild and restage.

```powershell
git status --short --branch
git diff -- composeApp/build.gradle.kts
Get-Content "$out/release-notes.md"
```

```powershell
if ((git branch --show-current) -ne 'master') { throw 'Expected master' }
git commit -m "build: version $version" -- composeApp/build.gradle.kts
if (git status --porcelain) { throw 'Check remaining changes before tagging' }
git tag -a $tag -m "sick $version" HEAD
git push --atomic origin HEAD:refs/heads/master "refs/tags/$tag"
gh release create $tag --repo $repo --verify-tag --title "sick $version" --notes-file "$out/release-notes.md" --latest @paths
```

For a draft with an authorized tag push, replace `--latest` with `--draft`.
After a timeout, check `git ls-remote origin`, `gh release list --repo $repo`
and `gh release view $tag --repo $repo` before retrying. Resume from the last
successful step. Upload missing files to an existing draft with
`gh release upload`. Publish a completed draft with
`gh release edit $tag --repo $repo --draft=false --latest` when authorized.
Keep published tags fixed.

## 5. Verify the published release

```powershell
git rev-parse "$tag^{commit}"
git ls-remote origin refs/heads/master "refs/tags/$tag^{}"
$release = gh api "repos/$repo/releases/latest" | ConvertFrom-Json
if ($release.tag_name -ne $tag -or $release.assets.Count -ne $assets.Count) {
    throw 'Check Latest and the release asset list'
}
foreach ($name in $assets) {
    $asset = $release.assets | Where-Object name -eq $name
    $hash = (Get-FileHash "$out/$name" -Algorithm SHA256).Hash
    if ($asset.state -ne 'uploaded' -or $asset.digest -ne "sha256:$hash") {
        throw "Check upload of $name"
    }
}
$release.html_url
```

Compare the local tag commit with the remote tag and the pushed `master`.
Check the notes and both **Source code** archives on the release page.
The [licence section](../README.md#license) requires the corresponding source
at the release tag. GitHub provides those archives automatically.

## 6. Optional Desktop copy

When requested, copy the same staged executable to the Windows Desktop.
The command replaces an existing `sick.exe`. A running instance keeps using
the previous version until restarted.

```powershell
$desktopExe = Join-Path ([Environment]::GetFolderPath('Desktop')) 'sick.exe'
$tempExe = "$desktopExe.$([guid]::NewGuid()).tmp"
$expected = (Get-FileHash "$out/sick.exe").Hash
Copy-Item -LiteralPath "$out/sick.exe" -Destination $tempExe
if ((Get-FileHash $tempExe).Hash -ne $expected) { throw 'Staged copy mismatch' }
[IO.File]::Move($tempExe, $desktopExe, $true)
if ((Get-FileHash $desktopExe).Hash -ne $expected) { throw 'Desktop copy mismatch' }
```
