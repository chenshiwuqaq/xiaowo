# Install a new local Jenkins timer job. The Windows service never runs the repo build as SYSTEM.
param([switch]$CheckOnly)
$ErrorActionPreference = 'Stop'
$name = 'xiaowo-github-master'
$task = 'Xiaowo-GitHub-Master'
$base = Join-Path $env:USERPROFILE 'AppData\Local\XiaowoCI'
$homeDir = 'C:\ProgramData\Jenkins\.jenkins'
$job = Join-Path "$homeDir\jobs" $name
$reflog='E:\deskTop\xiaowo\.git\logs\refs\remotes\origin\master'
if (!(Test-Path -LiteralPath $reflog)) {throw 'Missing local origin/master reflog'}
$command = @'
$ErrorActionPreference='Stop'
$line=Get-Content -LiteralPath 'REFPATH' -Encoding UTF8 -Tail 1
if ($line -cnotmatch '^[0-9a-f]{40} ([0-9a-f]{40}) .+\tupdate by push$') {
    Write-Host 'No local master push'
    exit 0
}
$revision=$Matches[1]
if ($revision -eq (Get-Content -LiteralPath 'MARKPATH' -Raw).Trim()) {
    Write-Host 'No new local master push'
    exit 0
}
$task='Xiaowo-GitHub-Master'
$last=(Get-ScheduledTaskInfo -TaskName $task).LastRunTime
if ((Get-ScheduledTask -TaskName $task).State -eq 'Running') {throw 'Previous worker still running'}
Start-ScheduledTask -TaskName $task
for ($i=0;$i -lt 540;$i++){
    Start-Sleep -Seconds 3
    $info=Get-ScheduledTaskInfo -TaskName $task
    if ($info.LastRunTime -le $last) {
        if ($i -gt 10) {throw 'Worker did not start. Sign in to Windows.'}
        continue
    }
    if ((Get-ScheduledTask -TaskName $task).State -eq 'Running') {continue}
    if (Test-Path -LiteralPath 'LOGPATH') { Get-Content -LiteralPath 'LOGPATH' -Encoding UTF8 -Tail 24 }
    if ($info.LastTaskResult -ne 0) { throw ('Worker error ' + $info.LastTaskResult) }
    exit 0
}
throw 'Worker timeout'
'@
if ($base -notmatch '^[A-Za-z]:\\[\w.\\ -]+$') {throw 'Unexpected local profile path'}
$command = $command.Replace('LOGPATH',"$base\last.log")
$command = $command.Replace('REFPATH',$reflog).Replace('MARKPATH',"$base\last-push")
[void][scriptblock]::Create($command)
# Windows PowerShell Unicode command transport preserves non-ASCII profile paths.
$encoded=[Convert]::ToBase64String([Text.Encoding]::Unicode.GetBytes($command))
$config = @"
<project>
  <description>GitHub master to Xiaowo. Check local push record only. One attempt per new local master push.</description>
  <keepDependencies>false</keepDependencies>
  <properties>
    <jenkins.model.BuildDiscarderProperty>
      <strategy class="hudson.tasks.LogRotator">
        <daysToKeep>14</daysToKeep><numToKeep>120</numToKeep>
        <artifactDaysToKeep>-1</artifactDaysToKeep><artifactNumToKeep>-1</artifactNumToKeep>
      </strategy>
    </jenkins.model.BuildDiscarderProperty>
  </properties>
  <scm class="hudson.scm.NullSCM"/>
  <canRoam>true</canRoam>
  <disabled>false</disabled>
  <triggers><hudson.triggers.TimerTrigger><spec>H/2 * * * *</spec></hudson.triggers.TimerTrigger></triggers>
  <concurrentBuild>false</concurrentBuild>
  <builders><hudson.tasks.BatchFile><command>@echo off
C:\Windows\System32\WindowsPowerShell\v1.0\powershell.exe -NoProfile -NonInteractive -EncodedCommand $encoded
exit /b %ERRORLEVEL%</command></hudson.tasks.BatchFile></builders>
  <publishers/><buildWrappers/>
</project>
"@
[void]([xml]$config)
if ($CheckOnly) {Write-Host 'Job XML and trigger verified'; exit 0}
if (!([Security.Principal.WindowsPrincipal][Security.Principal.WindowsIdentity]::GetCurrent()).IsInRole([Security.Principal.WindowsBuiltInRole]::Administrator)) { throw 'Administrator required' }
foreach ($file in 'release','known_hosts','ci.py') {
    if (!(Test-Path "$base\$file")) {throw "Missing $file. Run setup from your normal Windows account."}
}
$owner=[Security.Principal.WindowsIdentity]::GetCurrent().Name
if (!(Test-Path 'E:\python\pythonw.exe')) {throw 'Missing pythonw'}
$action=New-ScheduledTaskAction -Execute 'E:\python\pythonw.exe' -Argument ('-I -X utf8 "' + $base + '\ci.py" --local-push') -WorkingDirectory $base
$user=New-ScheduledTaskPrincipal -UserId $owner -LogonType Interactive -RunLevel Limited
$settings=New-ScheduledTaskSettingsSet -AllowStartIfOnBatteries -DontStopIfGoingOnBatteries -ExecutionTimeLimit (New-TimeSpan -Minutes 26) -MultipleInstances IgnoreNew
$prior=Get-ScheduledTask -TaskName $task -ErrorAction SilentlyContinue
if ($prior -and $prior.Description -ne 'Xiaowo CI worker') {throw 'Task name already in use'}
if ((Test-Path "$job\config.xml") -and !(Select-String -Quiet -SimpleMatch 'GitHub master to Xiaowo' -Path "$job\config.xml")) {throw 'Unmanaged job exists'}
if ($prior.State -eq 'Running') {
    Write-Host 'Waiting for active worker to finish...'
    $deadline=(Get-Date).AddMinutes(27)
    while ((Get-ScheduledTask -TaskName $task).State -eq 'Running') {
        if ((Get-Date) -gt $deadline) {throw 'Worker still running'}
        Start-Sleep 2
    }
}
if (Test-Path "$job\config.xml") {Copy-Item "$job\config.xml" "$job\config.before-local-push.bak" -Force}
Stop-Service Jenkins
try {
    if ((Get-ScheduledTask -TaskName $task -ErrorAction SilentlyContinue).State -eq 'Running') {throw 'Worker busy'}
    $line=Get-Content -LiteralPath $reflog -Encoding UTF8 -Tail 1
    if ($line -cnotmatch '^[0-9a-f]{40} ([0-9a-f]{40}) ') {throw 'Invalid origin/master reflog'}
    [IO.File]::WriteAllText("$base\last-push",$Matches[1])
    Copy-Item -LiteralPath "$PSScriptRoot\xiaowo_health.py" -Destination "$base\xiaowo_health.py" -Force
    Copy-Item -LiteralPath "$PSScriptRoot\ci.py" -Destination "$base\ci.py" -Force
    Register-ScheduledTask -TaskName $task -Description 'Xiaowo CI worker' -Action $action -Principal $user -Settings $settings -Force | Out-Null
    New-Item -ItemType Directory -Force -Path $job | Out-Null
    [IO.File]::WriteAllText("$job\config.xml",$config,[Text.UTF8Encoding]::new($false))
} finally {
    Start-Service Jenkins
}
for ($i=0;$i -lt 60;$i++) {
    Start-Sleep 2
    try { $r=Invoke-WebRequest -Uri 'http://127.0.0.1:9090/login' -NoProxy -TimeoutSec 3 } catch {continue}
    if ($r.StatusCode -eq 200 -and $r.Headers['X-Jenkins']) {
        Write-Host 'Jenkins online. Check http://127.0.0.1:9090/job/xiaowo-github-master/'
        exit 0
    }
}
throw 'Jenkins restart not confirmed'
