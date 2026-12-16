# Releasing sick

## Publish from a tag

[Release](../.github/workflows/release.yml) runs on a new SemVer tag pushed
to GitHub. The tagged commit must include the workflow. The repository's
existing tags use `vX.Y.Z`. Bare `X.Y.Z` also works. Choose one tag per version.

Review the changes, the [third-party notices](../THIRD-PARTY-NOTICES.md)
and the commit subjects before tagging. For example, from a clean `master`
with the intended commits and an unused version, run

```bash
git fetch origin --tags
git status --short --branch
git log --oneline v1.5.0..HEAD
git tag -a v1.6.0 -m "sick 1.6.0"
git push --atomic origin master refs/tags/v1.6.0
```

Pushing just the tag also works if the commit is already on GitHub. No
version edit or separate release command is needed. The workflow uses the
repository's built-in token. Only the publication job needs `contents: write`.

- The release title uses the full version without the optional `v`.
  A tag like `v1.6.0-rc.1` creates a GitHub pre-release and leaves Latest
  unchanged. Build metadata such as `+build.7` is kept in the release title.
- Both launchers keep the full version as `sick.version`. The numeric
  `jpackage` version uses `MAJOR.MINOR.PATCH`. To meet the macOS and MSI
  requirements, the workflow clamps major to 1–255, minor to 0–255 and
  patch to 0–65535. The GitHub version stays unchanged.
- Release notes list commit subjects in chronological order since the nearest
  reachable earlier stable SemVer tag. For a pre-release, earlier pre-release
  tags also count. Without a matching tag, the full history is used.
- Windows x64 and Apple Silicon runners each run the JVM and phone tests,
  build their portable package and check its version. The Mac job also
  extracts the ZIP and checks the ad hoc signature. The workflow does not
  notarize the app or launch the interactive game.

## Release files and verification

Once both builds succeed, the publication job checks that the tag still
points at the tested commit and publishes six assets.

| File | Contents |
| --- | --- |
| `sick.exe` | Windows x64 portable launcher with Java and libVLC |
| `sick-macos-arm64.zip` | Apple Silicon `sick.app` with Java and libVLC |
| `LICENSE` | Project licence |
| `THIRD-PARTY-NOTICES.md` | Dependency notices and source links |
| `VLC-COPYING.txt` | VLC licence |
| `SHA256SUMS.txt` | SHA-256 hashes of the five files above |

The job compares the uploaded digests with the local hashes for all six
assets. GitHub provides **Source code** archives from the release tag.
Keep published tags fixed. For manual checks, download the five files and
the checksum list into one directory and run `shasum -a 256 -c SHA256SUMS.txt`.
Test a Pack with audio and video, both windows, a phone joining and a Buzz
during a Buzz Window. See the [phone protocol](phone-protocol.md).

If a build fails, rerun the failed jobs from Actions. If publication fails,
check the release page first. An interrupted upload can leave a draft.
Review its assets and complete or remove that draft before retrying. A
verification failure after publication requires inspecting the published
release. The workflow never replaces an existing release.

## Local builds

For Apple Silicon, see the [macOS instructions](../README.md#portable-macos-app-for-apple-silicon).
Append `-PreleaseVersion=1.6.0` to reproduce a particular package version.
For a pre-release pass both values, e.g. `-PreleaseVersion=1.6.0-rc.1 -PnativeVersion=1.6.0`.

For Windows x64, use one PowerShell 7.4+ session at the repository root
with JDK 21, the .NET Framework 4 compiler and Node.js. The following steps
only prepare the Windows files and their local checksums. They do not publish.

```powershell
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
$version = '1.6.0'
$tag = "v$version"
```

### Test and build

```powershell
.\gradlew.bat "-PreleaseVersion=$version" :core:test :server:test :siq:test :composeApp:desktopTest :composeApp:packagePortableExe --console=plain
node --test server/src/test/js/phone.test.cjs
```

Stop on failure. Gradle writes test results to `<module>/build/test-results/`.
Check that the packaged version matches the requested version.

```powershell
$main = 'composeApp/build/compose/binaries/main'
$app = "$main/app/com.sick/app"
if ((Get-Content "$app/com.sick.cfg") -notcontains "java-options=-Djpackage.app-version=$version") {
    throw 'Packaged version mismatch'
}
```

### Stage the Windows files locally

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
Get-Content "$out/SHA256SUMS.txt"
```

If TCP port 8080 is free, run the staged `sick.exe`. Check the host window,
Shared Display, bundled libVLC initialization in `%LOCALAPPDATA%\sick\logs`,
and a phone joining at the host address. Exercise the changed features and
a Buzz during a Buzz Window. See the [phone protocol](phone-protocol.md)
for connection checks. If a game is running, leave it alone. Record any
skipped checks or tests run separately on another port.

### Optional Desktop copy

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
