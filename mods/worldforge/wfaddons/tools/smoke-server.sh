#!/usr/bin/env bash
# Windows x64 Forge smoke test. Runs the full staged addon set and exits cleanly.
set -euo pipefail
JARS="$(cd "$1" && pwd)"
WORK="$(mktemp -d)"
FORGE="1.20.1-47.4.28"
SERVER_PID=""
LOG_PID=""
start_log_follow() {
  if [ -n "$LOG_PID" ]; then kill "$LOG_PID" 2>/dev/null || true; wait "$LOG_PID" 2>/dev/null || true; fi
  tail -n +1 -f server.log &
  LOG_PID=$!
}
stop_log_follow() {
  if [ -n "$LOG_PID" ]; then kill "$LOG_PID" 2>/dev/null || true; wait "$LOG_PID" 2>/dev/null || true; LOG_PID=""; fi
}
start_server() {
  # Git Bash on Windows may close coprocess file descriptors before the
  # background Java process inherits them. Use a normal pipeline instead;
  # commands are still delivered through the append-only input file.
  echo "[smoke] Launching Forge server process"
  tail -n +1 -f in.txt | java -Xmx3G @user_jvm_args.txt @libraries/net/minecraftforge/forge/$FORGE/win_args.txt nogui \
    > server.log 2>&1 &
  SERVER_PID=$!
  start_log_follow
}
cleanup() {
  if [ -n "$SERVER_PID" ]; then
    printf '%s\n' "stop" >> "$WORK/in.txt" 2>/dev/null || true
    for _ in $(seq 1 30); do
      kill -0 "$SERVER_PID" 2>/dev/null || break
      sleep 2
    done
    taskkill.exe //PID "$SERVER_PID" //T //F >/dev/null 2>&1 || true
    wait "$SERVER_PID" 2>/dev/null || true
    SERVER_PID=""
  fi
  stop_log_follow
  if [ -f "$WORK/server.log" ]; then
    echo "--- Forge server log tail ---"
    tail -60 "$WORK/server.log"
    cp "$WORK/server.log" "$RUNNER_TEMP/worldforge-smoke-server.log" 2>/dev/null || true
  fi
  rm -rf "$WORK"
}
trap cleanup EXIT
cd "$WORK"
echo "[smoke] Downloading pinned Forge $FORGE installer (maximum 3 minutes)"
curl --connect-timeout 20 --max-time 180 -fsSL -o installer.jar "https://maven.minecraftforge.net/net/minecraftforge/forge/$FORGE/forge-$FORGE-installer.jar"
echo "[smoke] Installing Forge server dependencies (maximum 10 minutes)"
python -c "import subprocess,sys; f=open('install.log','w',encoding='utf-8'); p=subprocess.run(['java','-jar','installer.jar','--installServer'],stdout=f,stderr=subprocess.STDOUT,timeout=600); f.close(); sys.exit(p.returncode)" || { tail -100 install.log; echo "ERROR: Forge server installer failed or exceeded 10 minutes"; exit 2; }
echo "[smoke] Forge server installation completed"
echo "eula=true" > eula.txt
mkdir -p mods
cp "$JARS"/*.jar mods/
cat > server.properties <<'P'
online-mode=false
level-type=minecraft\:normal
generate-structures=false
view-distance=4
simulation-distance=4
spawn-protection=0
enable-command-block=false
P
: > in.txt
start_server
echo "[smoke] Waiting for first Forge server startup (maximum 6 minutes)"
ready=0
for _ in $(seq 1 120); do
  if grep -q 'Done (' server.log 2>/dev/null; then ready=1; break; fi
  if grep -aqE 'Mod loading has failed|Failed to start|Exception in thread "main"|java.lang.Error' server.log 2>/dev/null; then
    tail -120 server.log
    exit 3
  fi
  kill -0 "$SERVER_PID" 2>/dev/null || { tail -120 server.log; exit 3; }
  sleep 3
done
[ "$ready" = 1 ] || { tail -120 server.log; echo "ERROR: Windows Forge startup timed out after 6 minutes"; exit 3; }
echo "[smoke] Forge server ready; exercising addon commands"
for command in "list" "wftroops types" "wftroops fort list" "wftroops list" "wfsettle list" "wftrade ambush" "wfform" "worldforge" "wfaction list" "wfworldsim status" "wfworldsim geography"; do
  printf '%s\n' "$command" >> in.txt
  sleep 3
done
sleep 5
if grep -aqE '\[(ERROR|FATAL)\]|Mod loading has failed|Exception in thread|Caused by:' server.log; then
  grep -aiE '\[(ERROR|FATAL)\]|Mod loading has failed|Exception in thread|Caused by:' server.log | head -80
  exit 4
fi
if ! grep -aqE 'Vanilla geography: regions=[1-9][0-9]*, samples=[1-9][0-9]*' server.log; then
  echo "ERROR: ordinary Minecraft chunks did not populate the canonical geography cache"
  tail -120 server.log
  exit 5
fi
printf '%s\n' "save-all flush" >> in.txt
sleep 3
printf '%s\n' "stop" >> in.txt
for _ in $(seq 1 60); do
  kill -0 "$SERVER_PID" 2>/dev/null || break
  sleep 1
done
wait "$SERVER_PID" 2>/dev/null || true
SERVER_PID=""
stop_input_pump
python -c "import json; from pathlib import Path; p=Path('world/worldforge/wf_world_geography.json'); d=json.loads(p.read_text(encoding='utf-8')); regions=d.get('regions',[]); cells=sum(len(r.get('cells',[])) for r in regions); assert d.get('schema_version')==1 and regions and cells>0, (p, d.get('schema_version'), len(regions), cells); print(f'VANILLA_GEOGRAPHY_CACHE_PERSIST=PASS regions={len(regions)} samples={cells}')"
: > in.txt
: > server.log
start_server
ready=0
for _ in $(seq 1 120); do
  if grep -q 'Done (' server.log 2>/dev/null; then ready=1; break; fi
  if grep -aqE 'Mod loading has failed|Failed to start|Exception in thread "main"|java.lang.Error' server.log 2>/dev/null; then tail -120 server.log; exit 6; fi
  kill -0 "$SERVER_PID" 2>/dev/null || { tail -120 server.log; exit 6; }
  sleep 3
done
[ "$ready" = 1 ] || { tail -120 server.log; echo "ERROR: geography cache reload server timed out"; exit 6; }
printf '%s\n' "wfworldsim geography" >> in.txt
sleep 5
if ! grep -aqE 'Vanilla geography: regions=[1-9][0-9]*, samples=[1-9][0-9]*' server.log; then
  echo "ERROR: geography cache did not reload after server restart"
  tail -120 server.log
  exit 7
fi
printf '%s\n' "stop" >> in.txt
for _ in $(seq 1 60); do kill -0 "$SERVER_PID" 2>/dev/null || break; sleep 1; done
wait "$SERVER_PID" 2>/dev/null || true
SERVER_PID=""
stop_input_pump
echo "VANILLA_GEOGRAPHY_CACHE_RELOAD=PASS"
echo "WINDOWS_FORGE_ADDON_SMOKE=PASS"
