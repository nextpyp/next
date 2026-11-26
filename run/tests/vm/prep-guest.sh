#!/bin/bash
# Prepare a disposable VM for the tier-3 tests. Run inside the guest, as root, once; the VM is
# then snapshotted (vm/tier3.sh prepare) and every run starts from that snapshot.
#
# What a tier-3 test needs that a fresh guest does not have:
#   - the accounts of an install whose owner is not the website's account:
#       npowner   the install owner (an administrator, like ab690 on bartesaghilab-10)
#       npsvc     the account the website runs as (like nextpyp)
#       npadmin   a member of the admin group npadmins, neither of the two
#   - an NFS export with root_squash, mounted by the tests where they need it
#   - the stand-in apptainer as the system's apptainer, so systemd units find it too (the real
#     one is kept aside as apptainer.real). The website is a stand-in: no image to download.
#   - /etc/npt-tier3, the marker without which no tier-3 test runs: they change the machine.
set -euo pipefail
[ "$(id -u)" = 0 ] || { echo "prep-guest.sh: run as root" >&2; exit 1; }
repo=${1:?usage: prep-guest.sh <repo copy in the guest>}

getent group npadmins > /dev/null || groupadd -g 2100 npadmins
id npowner > /dev/null 2>&1 || useradd -u 2001 -m -s /bin/bash npowner
id npsvc > /dev/null 2>&1 || useradd -u 2002 -m -s /bin/bash npsvc
id npadmin > /dev/null 2>&1 || useradd -u 2003 -m -s /bin/bash -G npadmins npadmin
# The owner runs the installer with sudo, as an administrator does.
printf 'npowner ALL=(ALL) NOPASSWD: ALL\n' > /etc/sudoers.d/npt-npowner
chmod 440 /etc/sudoers.d/npt-npowner
visudo -cf /etc/sudoers.d/npt-npowner > /dev/null

# An export where root is nobody, as on bartesaghilab's NFS storage.
mkdir -p /srv/npt-export /mnt/npt-nfs
chmod 1777 /srv/npt-export
printf '/srv/npt-export 127.0.0.1(rw,sync,root_squash,no_subtree_check)\n' > /etc/exports.d/npt.exports
systemctl enable --now nfs-server > /dev/null 2>&1
exportfs -ra

# The stand-in apptainer, for every caller (systemd units included).
if [ -x /usr/bin/apptainer ] && [ ! -e /usr/bin/apptainer.real ] && ! grep -q npt /usr/bin/apptainer; then
	mv /usr/bin/apptainer /usr/bin/apptainer.real
fi
cat > /usr/bin/apptainer << EOF
#!/bin/bash
# tier-3 stand-in (run/tests/vm/prep-guest.sh): the fake apptainer, on the real machine.
export NPT_MACHINE=\${NPT_MACHINE:-/var/lib/npt-machine} NPT_REAL_PREFIXES=/
exec $repo/run/tests/fakes/apptainer "\$@"
EOF
chmod 755 /usr/bin/apptainer

# Nothing of an earlier, hand-made install may answer for a test's.
systemctl disable --now nextPYP > /dev/null 2>&1 || true
rm -f /etc/systemd/system/nextPYP*.service /etc/systemd/system/nextPYP*.timer
systemctl daemon-reload

printf 'prepared %s\n' "$(date -u +%FT%TZ)" > /etc/npt-tier3
echo "tier-3 guest ready"
