param([ValidateSet('evidence','target')][string]$Capture='evidence')
$ErrorActionPreference='Stop'
$run=[guid]::NewGuid().ToString('N')
$env:JAVA_TOOL_OPTIONS="-Dqueue.probe=true -Dqueue.testId=$run"
$id=[guid]::NewGuid().ToString()
foreach($round in 1,2){
 $start=Get-Date
 $log="evidence\$run-$round.log"
 $psi=New-Object System.Diagnostics.ProcessStartInfo
 $psi.FileName=$env:ComSpec
 $psi.Arguments="/d /c run.bat > $log 2>&1"
 $psi.WorkingDirectory=$pwd.Path
 $psi.UseShellExecute=$false
 $psi.CreateNoWindow=$true
 $proc=[Diagnostics.Process]::Start($psi)
 $signal=$null
 try {
  for($i=0;$i -lt 180;$i++){
   if($proc.HasExited){Get-Content $log -Tail 20; throw 'Launcher exited'}
   $signal=Get-ChildItem .runtime -Filter "probe-$run-*" | Where-Object {$_.LastWriteTime -gt $start -and $_.Name -match '^probe-[a-f0-9]+-\d+$' -and $_.Length} | Select-Object -First 1
   if($signal){break}
   Start-Sleep -Milliseconds 500
  }
  if(!$signal){throw 'Startup timeout'}
  $url="http://127.0.0.1:$(Get-Content $signal.FullName)"
  function Submit-Example($uuid,$tenant,$body,$delay){
   Invoke-RestMethod "$url/api/jobs" -Method Post -ContentType application/json -Headers @{'X-Queue'='local'} -Body (@{id=$uuid;tenant=$tenant;body=$body;priority=4;delaySeconds=$delay}|ConvertTo-Json)
  }
  if($round -eq 1){
   Submit-Example $id atlas 'three synthetic words' 0
   Submit-Example ([guid]::NewGuid().ToString()) nova 'another example' 0
   Submit-Example ([guid]::NewGuid().ToString()) atlas 'later' 180
   Start-Sleep -Seconds 3
  }
  $state=Invoke-RestMethod "$url/api"
  if(($state.jobs | Where-Object id -eq $id).words -ne 3){throw 'Missing result'}
  Write-Output "Round $round persisted 3 words"
  if($round -eq 2){
   foreach($mode in 'light','dark'){
    $edge='C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe'
    $argsList="--headless --disable-gpu --disable-background-networking --no-first-run --user-data-dir=""$pwd\.runtime\$run-$mode"" --window-size=1400,950 --virtual-time-budget=3000 --screenshot=""$pwd\$Capture\$mode.png"" $url/#$mode"
    $browser=Start-Process -FilePath $edge -WindowStyle Hidden -ArgumentList $argsList -PassThru
    if(!$browser.WaitForExit(30000) -or !(Test-Path "$Capture/$mode.png")){throw 'Capture failed'}
   }
  }
 } finally {
  if($signal){New-Item -ItemType File ($signal.FullName+'.stop') | Out-Null}
  if(!$proc.WaitForExit(30000)){throw 'Shutdown timeout'}
  Write-Output "Launcher exit $($proc.ExitCode) in $(((Get-Date)-$start).TotalSeconds)s $log"
  if($proc.ExitCode -ne 0){throw 'Launcher failed'}
 }
}
