# Names and signals that differ on Windows.
import os,signal,subprocess
WINDOWS=os.name=='nt'
def bloodle(root): return os.path.normpath(root+'/dist/bin/bloodle'+('.exe' if WINDOWS else ''))
GRADLEW='gradlew.bat' if WINDOWS else 'gradlew'
def gradlew(folder): return os.path.normpath(folder+'/'+GRADLEW)
def stop(p):
    """Stops a program started with start_new_session=True, and what it started."""
    if WINDOWS: subprocess.run(['taskkill','/T','/F','/PID',str(p.pid)],capture_output=True)
    else: os.killpg(p.pid,signal.SIGTERM)
    p.wait(20)
def stop_marked(mark):
    """Stops every program with `mark` as one of its arguments."""
    if WINDOWS: subprocess.run(['powershell','-NoProfile','-Command',"Get-CimInstance Win32_Process -Filter \"Name='java.exe'\" | Where-Object { \" $($_.CommandLine) \".Contains(' "+mark+" ') } | ForEach-Object { Stop-Process -Force -Id $_.ProcessId }"],capture_output=True)
    else: subprocess.run(['pkill','-f','--',mark+'( |$)'])
def without(text,folder):
    """`text` with D for the folder a project is in, however the system writes that."""
    for f in (folder.replace('/','\\\\'),folder.replace('/','\\')) if WINDOWS else (): text=text.replace(f,'D')
    return text.replace(folder,'D')
