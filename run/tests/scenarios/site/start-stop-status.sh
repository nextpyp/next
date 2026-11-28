#!/usr/bin/env bash
# npt: tier=2 tags=site needs=cli timeout=240
# nextpyp start, stop, restart and status in the binary. start reads config.toml with one run of
# the JVM, starts the host processor and the instance, and leaves nothing running when a later
# step fails. stop waits until everything is gone and signals only our own processors. On a site
# that systemd manages, a person's start and stop go through the unit. (A4, C8)
. "$(dirname "${BASH_SOURCE[0]}")/../../lib/npt.sh"
npt_test
npt_machine
me=$(/usr/bin/id -un)
echo nopasswd > "$NPT_MACHINE/sudo/policy.$me"

install=$(npt_permanent_dir install)
mkdir -p "$install/local" "$install/shared" "$install/exec/containers" "$install/data"
port=$(npt_site_port)
printf 'host = "127.0.0.1"\nport = "%s"\n' "$port" > "$install/config.toml"
printf 'version = "1.0.0"\npreviousVersion = ""\nowner = "%s"\nlocalDir = "%s"\nsharedDir = "%s"\nsharedExecDir = "%s"\nmode = "script"\n' \
	"$me" "$install/local" "$install/shared" "$install/exec" > "$install/installed.toml"
npt_image "$install/nextPYP.sif" web-1.0.0
# The stand-in host processor: a socket named after its pid, and it goes when asked.
cat > "$install/host-processor" << 'EOF2'
#!/bin/bash
sock=host-processor-$$
/usr/bin/python3 -I -c 'import socket, sys; socket.socket(socket.AF_UNIX).bind(sys.argv[1])' "$sock"
trap 'rm -f "$sock"; exit 0' TERM
while :; do sleep 0.2; done
EOF2
chmod +x "$install/host-processor"

# What the website container answers about config.toml.
cat > "$NPT_MACHINE/apptainer/exec/java" << EOF2
#!/bin/bash
echo "java \$*" >> "$NPT_MACHINE/java.calls"
case "\${!#}" in
	start-settings)
		if [ -e "$NPT_MACHINE/old-cli" ]; then
			echo "unrecognized command: start-settings" >&2
			exit 1
		fi
		printf 'localDir=%s\nsharedDir=%s\nsharedExecDir=%s\nheapMiB=2048\njmx=\ndatabaseGB=1\noomdump=on\nbind=%s\nbind=%s\n' \
			"$install/local" "$install/shared" "$install/exec" "$install/data" "$install/not-there-yet"
		;;
	localdir) echo "$install/local" ;;
	shareddatadir) echo "$install/shared" ;;
	sharedexecdir) echo "$install/exec" ;;
	heapmib) echo 1024 ;;
	jmx | oomdump) echo ;;
	database_memgb) echo 1 ;;
	binds) echo '--bind "$install/data"' ;;
	*) echo "unrecognized command: \${!#}" >&2; exit 1 ;;
esac
EOF2
chmod +x "$NPT_MACHINE/apptainer/exec/java"

core() { npt_run --timeout 60 -- "$NPT_CLI" --color=never "$1" --here "$install" "${@:2}"; }
processors() { npt_count "$install/local/sock"/host-processor-*; }

# ---- start -------------------------------------------------------------------------------------
core start
npt_rc 0 "nextpyp start"
npt_out_has "Host processor started"
npt_out_has "skipping missing bind $install/not-there-yet"
npt_site_wait 5
npt_eq "$(grep -c start-settings "$NPT_MACHINE/java.calls")" 1 "runs of the JVM to read the settings"
start_call=$(npt_calls apptainer | grep "instance start" | tail -n 1)
for expected in "--bind $install/config.toml:/var/micromon/config.toml" "--bind $install/local " "--bind $install/shared " \
	"--bind $install/exec " "--bind $install/data " "--bind $install/local/sock:/run/nextpyp/sock" \
	"--writable-tmpfs --no-home" "$install/nextPYP.sif nextPYP"; do
	case "$start_call" in
		*"$expected"*) ;;
		*) npt_fail "the instance start has no [$expected]: $start_call" ;;
	esac
done
case "$start_call" in
	*not-there-yet*) npt_fail "a missing bind source was passed to apptainer" ;;
esac
for expected in "NEXTPYP_LOCAL=$install/local" "NEXTPYP_HEAPMIB=2048" "NEXTPYP_DATABASE_MEMGB=1" "NEXTPYP_OOMDUMP=on" \
	"PYP_CONFIG_HOST=$install/config.toml" "NEXTPYP_BIN=$install/nextpyp"; do
	grep -qxF "$expected" "$NPT_MACHINE/site/env" || npt_fail "the instance did not get [$expected]: $(tr '\n' ';' < "$NPT_MACHINE/site/env")"
done
grep -q "^NEXTPYP_HOSTPROCESSOR_PID=[0-9][0-9]*$" "$NPT_MACHINE/site/env" || npt_fail "the instance was not told the host processor's pid"
grep -q "^NEXTPYP_APPTAINER_ARGS=--bind .*nextPYP.sif $" "$NPT_MACHINE/site/env" || npt_fail "the instance did not get its own arguments"
npt_eq "$(processors)" 1 "host processors after start"

core status
npt_rc 0 "nextpyp status"
npt_out_has "version: 1.0.0"
npt_out_has "website: running and answering"
core status --json
npt_out_has '"website": "running and answering"'

# ---- a second start changes nothing -----------------------------------------------------------
core start
npt_rc 0 "nextpyp start when it is already running"
npt_out_has "already running"
sleep 0.5
npt_eq "$(processors)" 1 "host processors after a second start"

# ---- stop: everything goes, and only what is ours is signalled ----------------------------
sleep 600 &
bystander=$!
: > "$install/local/sock/host-processor-$bystander"   # not a socket; and a pid that is not a processor
(cd "$install/local/sock" && /usr/bin/python3 -I -c 'import socket, sys; socket.socket(socket.AF_UNIX).bind(sys.argv[1])' "user-processor-$bystander-alice")
core stop
npt_rc 0 "nextpyp stop"
npt_out_has "is another program now; it was left alone"
npt_eq "$(npt_site_answer)" "" "the website after stop"
kill -0 "$bystander" 2> /dev/null || npt_fail "stop signalled a process that only shares a pid with a socket name"
kill "$bystander"; rm -f "$install/local/sock/user-processor-$bystander-alice" "$install/local/sock/host-processor-$bystander"
npt_eq "$(processors)" 0 "host processors after stop"
core stop
npt_rc 0 "nextpyp stop when nothing runs"
npt_out_has "nextPYP is not running."
core status
npt_out_has "website: stopped"

# ---- a start that fails leaves nothing running ---------------------------------------------
: > "$NPT_MACHINE/apptainer/start-fails"
core start
npt_rc 1 "nextpyp start when the instance cannot start"
npt_out_has "The nextPYP instance did not start."
npt_out_has "Stopped the host processor started for this attempt"
sleep 0.5
npt_eq "$(processors)" 0 "host processors after a failed start"
rm "$NPT_MACHINE/apptainer/start-fails"

# ---- the website's port is taken by another program: said before anything starts ----------
# (Two accounts starting one install, a second nextPYP on a login node: the instance used to
# start and the only trace was "Address already in use" in a log.)
/usr/bin/python3 -I -c 'import socket, sys, time
s = socket.socket(); s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
s.bind(("127.0.0.1", int(sys.argv[1]))); s.listen(); time.sleep(600)' "$port" &
squatter=$!
tries=50
while ! (exec 3<> "/dev/tcp/127.0.0.1/$port") 2> /dev/null && [ "$tries" -gt 0 ]; do sleep 0.1; tries=$((tries - 1)); done
starts_before=$(npt_calls apptainer | grep -c "instance start" || true)
core start
npt_rc 8 "nextpyp start when another program has the website's port"
npt_out_has "Port $port is already in use on this machine."
npt_out_has "nextpyp config set web.port"
npt_eq "$(npt_calls apptainer | grep -c "instance start" || true)" "$starts_before" "instance starts while the port was taken"
sleep 0.5
npt_eq "$(processors)" 0 "host processors after a start refused for its port"
kill "$squatter"; wait "$squatter" 2> /dev/null || true

# ---- a website container from before start-settings is asked the old way -------------------
: > "$NPT_MACHINE/old-cli"
: > "$NPT_MACHINE/java.calls"
core restart
npt_rc 0 "nextpyp restart with an older website container"
npt_site_wait 5
grep -q "heapmib" "$NPT_MACHINE/java.calls" || npt_fail "the older CLI was not asked value by value"
grep -qxF "NEXTPYP_HEAPMIB=1024" "$NPT_MACHINE/site/env" || npt_fail "the older CLI's answers were not used"
rm "$NPT_MACHINE/old-cli"
core stop
npt_rc 0 "stop before the next part"

# ---- an install left between two releases is not started -----------------------------------
mkdir -p "$install/.np/txn"
printf 'format=1\nid=t1\nkind=upgrade\nowner_pid=4000000\nowner_host=%s\nowner_boot=%s\nowner_start=1\nfrom=a\nto=b\nphase=SWITCHING\n' \
	"$(cat /proc/sys/kernel/hostname)" "$(cat /proc/sys/kernel/random/boot_id)" > "$install/.np/txn/active"
core start
npt_rc 8 "nextpyp start over an unfinished upgrade"
npt_out_has "Run: nextpyp recover"
npt_eq "$(processors)" 0 "host processors after a refused start"
rm -rf "$install/.np"

# ---- a site that systemd manages: a person's start and stop go through the unit ------------
cat > "$install/unit-start" << EOF2
#!/bin/bash
exec "$NPT_CLI" --color=never start --here "$install"
EOF2
cat > "$install/unit-stop" << EOF2
#!/bin/bash
exec "$NPT_CLI" --color=never stop --here "$install"
EOF2
chmod +x "$install/unit-start" "$install/unit-stop"
npt_unit nextPYP.service << EOF2
[Service]
Type=forking
User=$me
ExecStart=$install/unit-start
ExecStop=$install/unit-stop
EOF2
core start
npt_rc 0 "nextpyp start on a site systemd manages"
npt_out_has "managed by systemd"
npt_called root systemctl "start nextPYP"
npt_site_wait 5
npt_run -- systemctl is-active nextPYP
npt_rc 0 "the unit after nextpyp start"
core status
npt_out_has "managed by: systemd"
core stop
npt_rc 0 "nextpyp stop on a site systemd manages"
npt_called root systemctl "stop nextPYP"
npt_run -- systemctl is-active nextPYP
npt_rc 3 "the unit after nextpyp stop"
npt_eq "$(npt_site_answer)" "" "the website after stop through the unit"

npt_kill_world
npt_done
