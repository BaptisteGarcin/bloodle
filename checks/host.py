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
