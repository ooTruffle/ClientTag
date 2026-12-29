#requires -Version 7.4
<#
.SYNOPSIS
    Builds every ClientTag jar and releases them on GitHub and Modrinth.

.DESCRIPTION
    1. Checks everything that could go wrong (git state, release notes, logins).
    2. Sets mod.version in stonecutter.properties.toml and runs `gradlew buildAll`.
    3. Asks for confirmation, then commits the version bump and pushes it.
    4. Creates the GitHub release as a draft, uploads each jar to Modrinth as its own version,
       and only then publishes the draft - so the in-game updater never sees a half-done release.

    If it fails partway through, run it again with -SkipBuild: whatever is already uploaded is kept.

    Needs `gh auth login`, the MODRINTH_TOKEN environment variable (scopes: Read user data,
    Read projects, Read versions, Create versions), and modrinth.project in gradle.properties.

.EXAMPLE
    pwsh scripts/release.ps1 1.2.17 -DryRun
.EXAMPLE
    pwsh scripts/release.ps1 1.2.17 -Message "client health reports"
#>
param(
    # The version to release, e.g. 1.2.17.
    [Parameter(Mandatory, Position = 0)]
    [ValidatePattern('^\d+\.\d+\.\d+$')]
    [string] $Version,

    # Summary for the version bump commit: "1.2.17: <message>".
    [string] $Message,

    # The changelog, used on both sites.
    [string] $Notes = 'release-notes.md',

    # Check and build, but commit, push and upload nothing.
    [switch] $DryRun,

    # Use the jars already in build/libs/<version>.
    [switch] $SkipBuild
)

$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
Set-Location (Split-Path $PSScriptRoot)

$branch = 'master'
$tag = "V$Version"
$api = 'https://api.modrinth.com/v2'
$propertiesFile = Join-Path $PWD 'stonecutter.properties.toml'
$jarDir = Join-Path $PWD "build/libs/$Version"

function Step([string] $text) { Write-Host "`n==> $text" -ForegroundColor Cyan }

# A problem stops a real release; a dry run lists it and carries on.
function Problem([string] $text) {
    if (-not $DryRun) { throw $text }
    Write-Host "  would stop here: $text" -ForegroundColor Yellow
}

$token = $env:MODRINTH_TOKEN
if (-not $token) { $token = [Environment]::GetEnvironmentVariable('MODRINTH_TOKEN', 'User') }

function Modrinth([string] $path, $body) {
    $request = @{ Uri = "$api/$path"; UserAgent = 'mod-release-script/1.0'; Headers = @{} }
    if ($token) { $request.Headers.Authorization = $token }
    if ($body) { $request.Method = 'Post'; $request.Body = $body }
    Invoke-RestMethod @request
}

# --- Checks ---------------------------------------------------------------------------------

Step 'Checking git'
git fetch --quiet origin $branch
$current = git branch --show-current
if ($current -ne $branch) { Problem "you're on '$current', not $branch" }
$changed = @(git status --porcelain --untracked-files=no)
if ($changed) { Problem "$($changed.Count) tracked file(s) have uncommitted changes" }
# These would end up in the jars without being in the repository.
$untracked = @(git ls-files --others --exclude-standard -- src)
if ($untracked) { Problem "untracked files in src: $($untracked -join ', ')" }
if ([int](git rev-list --count "HEAD..origin/$branch")) { Problem "origin/$branch has commits you don't; pull first" }
if (git ls-remote --tags origin "refs/tags/$tag") { Problem "$tag is already released on GitHub" }

Step 'Checking GitHub'
gh auth status | Out-Null
$releases = @(gh release list --limit 100 --json 'tagName,isDraft,isLatest' | ConvertFrom-Json)
$existing = $releases | Where-Object tagName -eq $tag
if ($existing -and -not $existing.isDraft) { Problem "$tag is already published on GitHub" }

Step 'Checking the release notes'
$changelog = (Test-Path $Notes) ? "$(Get-Content $Notes -Raw)".Replace("`r", '').Trim() : ''
$latest = ($releases | Where-Object isLatest).tagName
if (-not $changelog) {
    Problem "$Notes is missing or empty"
} elseif ($latest -and $latest -ne $tag) {
    $previous = (gh release view $latest --json body | ConvertFrom-Json).body
    if ("$previous".Replace("`r", '').Trim() -eq $changelog) { Problem "$Notes still has the notes from $latest" }
}

Step 'Checking Modrinth'
$slug = [regex]::Match((Get-Content gradle.properties -Raw), '(?m)^modrinth\.project=[ \t]*([^\s]+)').Groups[1].Value
$project = $null
$uploaded = @()
if (-not $token) {
    Problem 'MODRINTH_TOKEN is not set'
} else {
    try { Write-Host "  signed in as $((Modrinth 'user').username)" }
    catch { Problem "Modrinth didn't accept MODRINTH_TOKEN: $_" }
}
if (-not $slug) {
    Problem 'modrinth.project is not set in gradle.properties'
} else {
    try {
        $project = Modrinth "project/$slug"
        $uploaded = @(Modrinth "project/$slug/version" | ForEach-Object { $_ })
        Write-Host "  project: $($project.title) ($($project.status))"
    } catch { Problem "couldn't read Modrinth project '$slug': $_" }
}

# Gradle has to run on Java 25: JAVA_HOME if that's one, else a JDK IntelliJ or Gradle downloaded.
$jdk = $null
if (-not $SkipBuild) {
    Step 'Finding a Java 25 JDK'
    $candidates = @($env:JAVA_HOME) + @(Get-ChildItem "$HOME/.jdks", "$HOME/.gradle/jdks" -Directory -ErrorAction Ignore).FullName
    $jdk = $candidates | Where-Object {
        $_ -and (Test-Path "$_/bin/javac.exe") -and (Test-Path "$_/release") -and
            (Select-String -Path "$_/release" -Pattern '^JAVA_VERSION="25[."]' -Quiet)
    } | Select-Object -First 1
    if (-not $jdk) { throw 'no Java 25 JDK found; set JAVA_HOME to one' }
    Write-Host "  $jdk"
}

# --- What to upload -------------------------------------------------------------------------

# One jar for each ["<minecraft version>"] section of stonecutter.properties.toml.
$original = [IO.File]::ReadAllText($propertiesFile)
$gameVersions = @(Modrinth 'tag/game_version' | ForEach-Object { $_ } | Where-Object version_type -eq 'release').version
$oneconfig = (Modrinth 'project/oneconfig').id
$osl = (Modrinth 'project/osl').id

$sections = [regex]::Matches($original, '(?m)^\["(?<mc>[^"]+)"\]\s*^mod\.mc_compat = "(?<compat>[^"]+)"')
if (-not $sections.Count) { throw 'found no Minecraft versions in stonecutter.properties.toml' }
$builds = foreach ($section in $sections) {
    $mc = $section.Groups['mc'].Value
    $compat = $section.Groups['compat'].Value
    # "~26.1" also covers 26.1.1, 26.1.2...
    $supported = @($gameVersions | Where-Object { $_ -eq $mc -or ($compat -eq "~$mc" -and $_.StartsWith("$mc.")) })
    if (-not $supported) { throw "Modrinth doesn't know Minecraft $mc" }

    $loader = $mc -eq '1.8.9' ? 'ornithe' : 'fabric'
    $dependencies = @(@{ project_id = $oneconfig; dependency_type = 'optional' })
    if ($loader -eq 'ornithe') { $dependencies += @{ project_id = $osl; dependency_type = 'required' } }

    [pscustomobject]@{
        Jar  = Join-Path $jarDir "ClientTag-$Version-${mc}_$loader.jar"
        Data = [ordered]@{
            project_id     = $project.id
            name           = "ClientTag $Version ($mc)"
            version_number = "$Version+$mc"
            version_type   = 'release'
            changelog      = $changelog
            game_versions  = $supported
            loaders        = @($loader)
            dependencies   = $dependencies
            featured       = $false
            file_parts     = @('file')
            primary_file   = 'file'
        }
    }
}

# --- Build ----------------------------------------------------------------------------------

$versionLine = '(?m)^mod\.version = "[^"]*"'
if ([regex]::Matches($original, $versionLine).Count -ne 1) { throw 'expected one mod.version in stonecutter.properties.toml' }
$bumped = $original -replace $versionLine, "mod.version = `"$Version`""
$keepBump = $false
try {
    if ($bumped -cne $original) { [IO.File]::WriteAllText($propertiesFile, $bumped) }

    if (-not $SkipBuild) {
        Step "Building $Version"
        if (Test-Path $jarDir) { Remove-Item $jarDir -Recurse }
        & ./gradlew.bat buildAll '-Pclienttag.versions=all' "-Dorg.gradle.java.home=$jdk"
    }
    foreach ($build in $builds) {
        if (-not (Test-Path $build.Jar)) { throw "missing jar: $($build.Jar)" }
    }

    # Already on Modrinth from an earlier, interrupted run?
    foreach ($build in $builds) {
        $match = $uploaded | Where-Object version_number -eq $build.Data.version_number | Select-Object -First 1
        $build | Add-Member Uploaded ([bool] $match)
        if ($match -and $match.files[0].hashes.sha512 -ne (Get-FileHash $build.Jar -Algorithm SHA512).Hash) {
            Problem "$($build.Data.version_number) is on Modrinth with a different jar; delete it there first"
        }
    }

    Step "Ready to release $tag"
    $builds | ForEach-Object {
        [pscustomobject]@{
            Jar       = Split-Path $_.Jar -Leaf
            Loader    = $_.Data.loaders -join ', '
            Minecraft = $_.Data.game_versions -join ', '
            Modrinth  = $_.Uploaded ? 'already uploaded' : 'will upload'
        }
    } | Format-Table | Out-Host
    Write-Host $changelog

    if ($DryRun) {
        Write-Host "`nDry run: nothing was committed, pushed or uploaded." -ForegroundColor Green
        return
    }
    if ((Read-Host "`nRelease $tag on GitHub and Modrinth? (y/N)") -notin 'y', 'yes') {
        Write-Host 'Cancelled.'
        return
    }

    # --- Release ----------------------------------------------------------------------------

    if ($bumped -cne $original) {
        Step 'Committing the version bump'
        git commit --quiet -m ($Message ? "${Version}: $Message" : $Version) -- $propertiesFile
    }
    $keepBump = $true
} finally {
    if (-not $keepBump -and $bumped -cne $original) { [IO.File]::WriteAllText($propertiesFile, $original) }
}

git push origin $branch
$commit = git rev-parse HEAD

Step 'Drafting the GitHub release'
$jars = @($builds.Jar)
if ($existing) {
    gh release upload $tag @jars --clobber
    gh release edit $tag --target $commit --title $tag --notes-file $Notes
} else {
    gh release create $tag @jars --draft --target $commit --title $tag --notes-file $Notes
}

Step 'Uploading to Modrinth'
foreach ($build in $builds | Where-Object { -not $_.Uploaded }) {
    $form = [Net.Http.MultipartFormDataContent]::new()
    try {
        $json = $build.Data | ConvertTo-Json -Depth 5
        $form.Add([Net.Http.StringContent]::new($json, [Text.Encoding]::UTF8, 'application/json'), '"data"')
        $file = [Net.Http.ByteArrayContent]::new([IO.File]::ReadAllBytes($build.Jar))
        $file.Headers.ContentType = 'application/java-archive'
        # Set by hand: Add(content, name, fileName) also sends a filename* with stray quotes in it.
        $file.Headers.ContentDisposition = "form-data; name=`"file`"; filename=`"$(Split-Path $build.Jar -Leaf)`""
        $form.Add($file)
        $created = Modrinth 'version' $form
        Write-Host "  $($build.Data.version_number) -> https://modrinth.com/mod/$slug/version/$($created.id)"
    } finally {
        $form.Dispose()
    }
}

Step 'Publishing the GitHub release'
gh release edit $tag --draft=false --latest
Write-Host "`nReleased $tag on GitHub and Modrinth." -ForegroundColor Green
