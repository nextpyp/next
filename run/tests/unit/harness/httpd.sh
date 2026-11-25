#!/usr/bin/env bash
# npt: tier=1 tags=harness,download timeout=120
# The download server, driven by the real curl and the real wget: whole files, resumed files,
# and each fault a download can meet (a cut connection, a stall, an error status, a server that
# ignores ranges, a channel republished between two requests), over HTTP and HTTPS.
. "$(dirname "${BASH_SOURCE[0]}")/../../lib/npt.sh"
npt_test

dist=$NPT_W/dist
other=$NPT_W/republished
mkdir -p "$dist" "$other"
head -c 300000 /dev/urandom > "$dist/big.bin"
echo "first build" > "$dist/SHA256SUMS"
echo "second build" > "$other/SHA256SUMS"
head -c 300000 /dev/urandom > "$other/big.bin"
sum=$(sha256sum < "$dist/big.bin")

npt_httpd "$dist"
url=$NPT_HTTPD_URL

# ---- a whole file -----------------------------------------------------------------------
npt_run -- curl --silent --show-error --fail -o "$NPT_W/a.bin" "$url/big.bin"
npt_rc 0 "curl of a whole file"
npt_eq "$(sha256sum < "$NPT_W/a.bin")" "$sum" "the file curl downloaded"
npt_run -- curl --silent --fail -o /dev/null "$url/nothing-here"
npt_rc 22 "curl of a file that is not there"
npt_run -- curl --silent --head "$url/big.bin"
npt_out_has "Content-Length: 300000"
npt_out_has "Accept-Ranges: bytes"

# ---- a connection cut part-way, then resumed --------------------------------------------
npt_httpd_faults "1 /big.bin truncate 100000"
npt_run -- curl --silent --show-error --fail -o "$NPT_W/b.bin" "$url/big.bin"
npt_rc 18 "curl when the connection is cut part-way"
npt_eq "$(stat -c %s "$NPT_W/b.bin")" 100000 "bytes kept from the cut download"
npt_run -- curl --silent --show-error --fail -C - -o "$NPT_W/b.bin" "$url/big.bin"
npt_rc 0 "curl resuming"
npt_eq "$(sha256sum < "$NPT_W/b.bin")" "$sum" "the file after the resume"
npt_httpd_requests /big.bin | grep -q "range=100000 status=206 sent=200000" \
	|| npt_fail "the server did not see a resume from byte 100000: $(tr '\n' ';' < "$NPT_HTTPD/requests")"

# The same with wget.
if command -v wget > /dev/null 2>&1; then
	npt_httpd_faults "1 /big.bin truncate 50000"
	npt_run -- wget --quiet --tries=1 -O "$NPT_W/w.bin" "$url/big.bin"
	npt_rc_not 0 "wget when the connection is cut part-way"
	npt_run -- wget --quiet --tries=1 --continue -O "$NPT_W/w.bin" "$url/big.bin"
	npt_rc 0 "wget resuming"
	npt_eq "$(sha256sum < "$NPT_W/w.bin")" "$sum" "the file wget resumed"
	npt_httpd_requests /big.bin | grep -q "range=50000 status=206" \
		|| npt_fail "the server did not see wget resume from byte 50000"
fi

# ---- a stall: bytes stop, the connection stays open ----------------------------------------
npt_httpd_faults "1 /big.bin stall 20000"
npt_run --timeout 30 -- curl --silent --show-error --fail --speed-limit 1 --speed-time 2 -o "$NPT_W/c.bin" "$url/big.bin"
npt_rc 28 "curl with a stall limit, when the server stalls"
npt_eq "$(stat -c %s "$NPT_W/c.bin")" 20000 "bytes received before the stall"

# ---- an error status, twice, then success ---------------------------------------------------
npt_httpd_faults "2 /big.bin status 503"
npt_run -- curl --silent --fail -o /dev/null "$url/big.bin"
npt_rc 22 "curl on a 503"
npt_run -- curl --silent --fail -o /dev/null "$url/big.bin"
npt_rc 22 "curl on the second 503"
npt_run -- curl --silent --fail -o /dev/null "$url/big.bin"
npt_rc 0 "curl once the rule is used up"

# ---- a server that ignores ranges ---------------------------------------------------------
head -c 1000 "$dist/big.bin" > "$NPT_W/d.bin"
npt_httpd_faults "* /big.bin no-range"
npt_run -- curl --silent --show-error --fail -C - -o "$NPT_W/d.bin" "$url/big.bin"
npt_rc 33 "curl resuming from a server that ignores ranges"

# ---- the channel is republished between two requests ------------------------------------
npt_httpd_faults
npt_run -- curl --silent --fail "$url/SHA256SUMS"
npt_out_has "first build"
npt_httpd_faults "1 /SHA256SUMS swap $other"
npt_run -- curl --silent --fail "$url/SHA256SUMS"
npt_out_has "second build"
npt_run -- curl --silent --fail -o "$NPT_W/e.bin" "$url/big.bin"
npt_eq "$(sha256sum < "$NPT_W/e.bin")" "$(sha256sum < "$other/big.bin")" "the file served after the republish"

# ---- nothing outside the served directory -----------------------------------------------
echo secret > "$NPT_W/secret"
npt_run -- curl --silent --fail --path-as-is "$url/../secret"
npt_rc 22 "a request that climbs out of the served directory"

# ---- HTTPS ----------------------------------------------------------------------------------
npt_kill_world
rm -rf "$NPT_HTTPD"
npt_httpd --tls "$dist"
npt_run -- curl --silent --show-error --fail -o "$NPT_W/t.bin" "$NPT_HTTPD_URL/big.bin"
npt_rc 60 "curl over HTTPS without trusting the certificate"
npt_run -- curl --silent --show-error --fail --cacert "$NPT_HTTPD_CA" -o "$NPT_W/t.bin" "$NPT_HTTPD_URL/big.bin"
npt_rc 0 "curl over HTTPS with the certificate"
npt_eq "$(sha256sum < "$NPT_W/t.bin")" "$sum" "the file downloaded over HTTPS"
if command -v wget > /dev/null 2>&1; then
	npt_run -- wget --quiet --tries=1 --ca-certificate="$NPT_HTTPD_CA" -O "$NPT_W/tw.bin" "$NPT_HTTPD_URL/big.bin"
	npt_rc 0 "wget over HTTPS with the certificate"
	npt_eq "$(sha256sum < "$NPT_W/tw.bin")" "$sum" "the file wget downloaded over HTTPS"
fi

npt_kill_world
npt_done
