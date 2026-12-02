#!/usr/bin/env python3
"""Copy nextPYP job directories without following symlinks.

The website writes a plan JSON file and a progress JSON path, then runs:

    python3 nextpyp_bundle.py --plan plan.json --progress progress.json

plan.json
    mode: "full" or "light"
    jobs: [{src, dst, oldDirName, newDirName}, ...]
    pathRewrites: [{old, new}, ...]   absolute path prefixes, longest wins
    renames: [{old, new}, ...]        directory-name substitutions (data_set, file names)
    light: filter rules, used only when mode is "light"
    extractTar / extractDir: unpack this archive before copying
    tarPath: write this archive after copying
    tarRoot: top-level directory name inside the archive
    removeAfterTar: path to delete after a successful archive (usually the bundle dir)

TOML files, small Relion STAR files under relion/ and the sub-volume lists (.txt)
in frealign/ and 3DAVG/ get the same path rewrites and renames as the folder and
file names, because they name those files. pyp's
JSON attempt records are left alone: pyp treats a record written for another
folder as absent.

Symlinks that point inside one of the source trees are retargeted at the matching
destination. Every other symlink is rewritten to an absolute path so a change in
directory depth cannot dangle it. Link targets are never copied.

Progress is rewritten atomically so the website can poll it.
"""

from __future__ import annotations

import argparse
import json
import os
import shutil
import socket
import stat
import subprocess
import sys
import tarfile
import tempfile
import threading
import time
import traceback
import urllib.request


CHUNK = 1024 * 1024
TOML_NAMES = {".pyp_config.toml", "pyp_params.toml"}
# Optimisation sets and optimisers are a few KB. Particle tables can be large and
# name no block folders, so they are copied as they are.
STAR_REWRITE_MAX = 4 * 1024 * 1024
# Sub-volume lists of the STA blocks: about 330 bytes per sub-volume.
SVA_LIST_DIRS = {"frealign", "3DAVG"}
SVA_LIST_REWRITE_MAX = 64 * 1024 * 1024
# Same numeric levels the website's log streamer uses.
LOG_INFO = 20
LOG_WARNING = 30
LOG_ERROR = 40
# Same made-up level pyp's TQDMLogger uses. The website draws it as a bar.
LOG_PROGRESS = -10
BAR_WIDTH = 10
# How often one bar may report, matching pyp's progress_min_interval_sec.
BAR_MIN_INTERVAL_SEC = 1.0
_LOG_COLOR = {LOG_INFO: 32, LOG_WARNING: 33, LOG_ERROR: 31}
_LOG_NAME = {LOG_INFO: "INFO", LOG_WARNING: "WARNING", LOG_ERROR: "ERROR"}
_rpc_id = 0


def _capitalize_log(message):
    chars = list(message)
    for i, ch in enumerate(chars):
        if ch.isalpha():
            chars[i] = ch.upper()
            break
    return "".join(chars)


def emit_log(message, level=LOG_INFO):
    """One record in pyp's log shape, on stdout and on the website stream.

    The finished SLURM file is read back with the same formatter as a pyp log.
    The website stream is what the open log uses while the job is running.
    """
    message = _capitalize_log(message)
    try:
        lineno = sys._getframe(1).f_lineno
    except ValueError:
        lineno = 0
    path = "nextpyp_bundle.py"
    stamp = time.strftime("%Y-%m-%d %H:%M:%S", time.localtime())
    color = _LOG_COLOR.get(level, 32)
    name = _LOG_NAME.get(level, "INFO")
    sys.stdout.write(
        "%s [\x1b[%dm%s\x1b[0m] \x1b[1m%s\x1b[0m:%s | %s\n"
        % (stamp, color, name, path, lineno, message)
    )
    sys.stdout.flush()
    _send_web_log(int(time.time() * 1000), level, "\x1b[1m%s\x1b[0m" % path, lineno, message)


def _send_web_log(timestamp, level, path, line, msg):
    host = os.environ.get("NEXTPYP_WEBHOST") or ""
    token = os.environ.get("NEXTPYP_TOKEN") or ""
    webid = os.environ.get("NEXTPYP_WEBID") or ""
    if not host or not token or not webid:
        return
    global _rpc_id
    _rpc_id += 1
    payload = {
        "jsonrpc": "2.0",
        "method": "log",
        "id": _rpc_id,
        "token": token,
        "params": {
            "webid": webid,
            "timestamp": timestamp,
            "level": level,
            "path": path,
            "line": line,
            "msg": msg,
        },
    }
    url = host.rstrip("/") + "/pyp"
    data = json.dumps(payload).encode("utf-8")
    try:
        req = urllib.request.Request(
            url, data=data, headers={"Content-Type": "application/json"}
        )
        with urllib.request.urlopen(req, timeout=5) as resp:
            resp.read()
    except Exception:
        # The stdout line is already the record. A missed stream update is not a failed copy.
        return


def _format_hms(seconds):
    seconds = int(seconds + 0.5)
    if seconds < 0:
        seconds = 0
    minutes, sec = divmod(seconds, 60)
    hours, minutes = divmod(minutes, 60)
    if hours:
        return "%d:%02d:%02d" % (hours, minutes, sec)
    return "%02d:%02d" % (minutes, sec)


def _format_rate(rate):
    if rate >= 100:
        return "%.0f" % rate
    if rate >= 10:
        return "%.1f" % rate
    return "%.2f" % rate


def format_tqdm_bar(desc, n, total, elapsed, rate, unit):
    """One tqdm line, in the shape the website already parses for pyp."""
    if total < 1:
        total = 1
    if n < 0:
        n = 0
    if n > total:
        n = total
    percent = int(100 * n / total)
    filled = BAR_WIDTH if n >= total else int(BAR_WIDTH * n / total)
    bar = ("#" * filled).ljust(BAR_WIDTH)
    if rate is None or n <= 0:
        remain = "?"
        rate_text = "?" + unit + "/s"
    else:
        remain = _format_hms((total - n) / rate) if rate > 0 else "00:00"
        rate_text = _format_rate(rate) + unit + "/s"
    pct = "%3d%%" % percent
    head = ("%s: %s" % (desc, pct)) if desc else pct
    return "%s|%s| %d/%d [%s<%s, %s]" % (
        head, bar, n, total, _format_hms(elapsed), remain, rate_text
    )


def scale_amount(done, total):
    """Fit a byte count into the integers the log bar parser reads."""
    if total <= 0:
        return None
    if done < 0:
        done = 0
    if done > total:
        done = total
    if total >= 1024 * 1024:
        scale = 1024 * 1024
        unit = "MB"
    else:
        scale = 1
        unit = "B"
    scaled_total = int(total // scale)
    if scaled_total < 1:
        scaled_total = 1
    scaled_done = int(done // scale)
    if done >= total:
        scaled_done = scaled_total
    elif scaled_done > scaled_total:
        scaled_done = scaled_total
    return scaled_done, scaled_total, unit


class TqdmBar(object):
    """Sampled tqdm bar. The log file and the live stream both get the samples.

    pyp writes every tick into the file and samples the website. A transfer of a
    large tree would fill the SLURM log with one line per megabyte, so both go
    out together, at the same one-second pace as pyp's website stream. The first
    reading and the finished bar are never dropped.
    """

    def __init__(self):
        self.desc = ""
        self.total = 0
        self.unit = "it"
        self.started = time.monotonic()
        self.sent_at = None
        self.sent_percent = None

    def reset(self, desc, total, unit):
        self.desc = desc
        self.total = total
        self.unit = unit
        self.started = time.monotonic()
        self.sent_at = None
        self.sent_percent = None

    def prepare(self, n, force):
        if self.total <= 0:
            return None
        if n < 0:
            n = 0
        if n > self.total:
            n = self.total
        percent = int(100 * n / self.total)
        now = time.monotonic()
        if not self._should_send(now, percent, force):
            return None
        self.sent_at = now
        self.sent_percent = percent
        elapsed = now - self.started
        # A few bytes copied in well under a tick otherwise reports millions of B/s.
        rate = (n / elapsed) if elapsed >= 0.05 and n > 0 else None
        return format_tqdm_bar(self.desc, n, self.total, elapsed, rate, self.unit)

    def _should_send(self, now, percent, force):
        if self.sent_at is None:
            return True
        if percent >= 100 and self.sent_percent != 100:
            return True
        if percent == self.sent_percent and not force:
            return False
        if force or percent >= 100:
            return True
        return now - self.sent_at >= BAR_MIN_INTERVAL_SEC


class PlanError(Exception):
    pass


class Progress:
    def __init__(self, path):
        self.path = path
        self.phase = "scanning"
        self.bytes_done = 0
        self.bytes_total = 0
        self.files_done = 0
        self.files_total = 0
        self.message = ""
        self.error = None
        self._last = 0.0
        self._last_log = 0.0
        self._bar = TqdmBar()
        self._bar_key = None
        self._bar_lock = threading.Lock()
        self.write(force=True)

    def log(self, line, level=LOG_INFO):
        emit_log(line, level)

    def write(self, force=False):
        now = time.time()
        if not force and now - self._last < 0.4:
            return
        self._last = now
        payload = {
            "phase": self.phase,
            "bytesDone": self.bytes_done,
            "bytesTotal": self.bytes_total,
            "filesDone": self.files_done,
            "filesTotal": self.files_total,
            "message": self.message,
            "error": self.error,
        }
        tmp = self.path + ".tmp"
        parent = os.path.dirname(self.path)
        if parent:
            os.makedirs(parent, exist_ok=True)
        with open(tmp, "w", encoding="utf-8") as handle:
            json.dump(payload, handle)
            handle.flush()
            os.fsync(handle.fileno())
        os.replace(tmp, self.path)
        self._log_progress(force)

    def _log_progress(self, force):
        # Unpack drives its own bar from bytes read off the archive.
        if self.phase == "unpacking":
            return
        if self.phase in ("copying", "packing"):
            counts = self._work_bar_counts()
            if counts is not None:
                done, total, unit = counts
                self.bar_scaled(
                    "Copying" if self.phase == "copying" else "Packing",
                    done, total, unit,
                    force or done >= total,
                )
                return
        now = time.time()
        if not force and now - self._last_log < 2.0:
            return
        self._last_log = now
        parts = [self.phase or "working"]
        if self.files_total:
            parts.append("%s/%s files" % (self.files_done, self.files_total))
        if self.bytes_total:
            parts.append("%s/%s bytes" % (self.bytes_done, self.bytes_total))
        if self.message:
            parts.append(self.message)
        self.log(" ".join(parts))

    def _work_bar_counts(self):
        if self.bytes_total > 0:
            return scale_amount(self.bytes_done, self.bytes_total)
        if self.files_total > 0:
            done = self.files_done
            if done > self.files_total:
                done = self.files_total
            return done, self.files_total, "it"
        return None

    def bar(self, desc, done, total, force=False):
        scaled = scale_amount(done, total)
        if scaled is None:
            return
        n, scaled_total, unit = scaled
        self.bar_scaled(desc, n, scaled_total, unit, force or done >= total)

    def bar_scaled(self, desc, done, total, unit, force=False):
        key = (desc, total, unit)
        with self._bar_lock:
            if key != self._bar_key:
                self._bar.reset(desc, total, unit)
                self._bar_key = key
            line = self._bar.prepare(done, force)
            if line is not None:
                # Keep a line intact when the unpack thread and the copy overlap.
                sys.stdout.write(line + "\n")
                sys.stdout.flush()
        if line is None:
            return
        _send_web_log(int(time.time() * 1000), LOG_PROGRESS, "", 0, line)

    def set_phase(self, phase, message=""):
        self.phase = phase
        self.message = message
        self.write(force=True)

    def advance(self, files=0, nbytes=0, message=""):
        self.files_done += files
        self.bytes_done += nbytes
        if message:
            self.message = message
        self.write()


def _expand_slurm_hostlist(hostlist):
    """Same compact hostlist expansion pyp uses for its startup line."""
    if not hostlist:
        return []
    parts = []
    buf = []
    depth = 0
    for ch in hostlist:
        if ch == "," and depth == 0:
            parts.append("".join(buf))
            buf = []
            continue
        if ch == "[":
            depth += 1
        elif ch == "]":
            depth -= 1
        buf.append(ch)
    if buf:
        parts.append("".join(buf))
    hosts = []
    for part in parts:
        part = part.strip()
        if not part:
            continue
        if "[" not in part:
            hosts.append(part)
            continue
        prefix, rest = part.split("[", 1)
        inner, suffix = rest.split("]", 1)
        for item in inner.split(","):
            item = item.strip()
            if "-" in item:
                start, end = item.split("-", 1)
                width = len(start)
                for i in range(int(start), int(end) + 1):
                    hosts.append("%s%s%s" % (prefix, str(i).zfill(width), suffix))
            else:
                hosts.append("%s%s%s" % (prefix, item, suffix))
    return hosts


def _slurm_hosts():
    raw = os.environ.get("SLURM_JOB_NODELIST") or os.environ.get("SLURM_NODELIST") or ""
    scontrol = shutil.which("scontrol")
    if raw and scontrol:
        try:
            out = subprocess.check_output(
                [scontrol, "show", "hostnames", raw],
                stderr=subprocess.DEVNULL,
            )
            names = [line.strip() for line in out.decode("utf-8", "replace").splitlines() if line.strip()]
            if names:
                return names
        except (OSError, subprocess.CalledProcessError):
            pass
    return _expand_slurm_hostlist(raw)


def _resource_phrase(tasks, memory):
    text = "%d task(s)" % tasks
    if memory:
        text += " and " + memory
    return text


def log_assigned_resources():
    """Same opening line as pyp_main.describe_allocation."""
    raw_tasks = (os.environ.get("SLURM_CPUS_PER_TASK") or os.environ.get("SLURM_NTASKS") or "1").strip()
    try:
        tasks = int(raw_tasks)
    except ValueError:
        tasks = 1
    if tasks < 1:
        tasks = 1
    mem_mb = (os.environ.get("SLURM_MEM_PER_NODE") or "").strip()
    memory = ""
    mem_value = None
    if mem_mb.isdigit():
        mem_value = int(mem_mb)
        memory = "%d GB of RAM" % int(round(mem_value / 1024.0))
    hosts = _slurm_hosts()
    if len(hosts) <= 1:
        where = socket.gethostname()
        used = _resource_phrase(tasks, memory)
    else:
        listed = ", ".join(hosts[:4])
        if len(hosts) > 4:
            listed += ", and %d more" % (len(hosts) - 4)
        where = "%d nodes (%s)" % (len(hosts), listed)
        memory_total = ""
        if mem_value is not None:
            memory_total = "%d GB of RAM" % int(round(mem_value * len(hosts) / 1024.0))
        used = "%s (%s per node)" % (
            _resource_phrase(tasks * len(hosts), memory_total),
            _resource_phrase(tasks, memory),
        )
    jobid = os.environ.get("SLURM_ARRAY_JOB_ID")
    taskid = os.environ.get("SLURM_ARRAY_TASK_ID")
    if jobid and taskid:
        jobid = "%s_%s" % (jobid, taskid)
    else:
        jobid = os.environ.get("SLURM_JOB_ID")
    if jobid:
        emit_log("Job %s running on %s using %s" % (jobid, where, used))
    else:
        emit_log("Running on %s using %s" % (where, used))


def load_plan(path):
    with open(path, "r", encoding="utf-8") as handle:
        plan = json.load(handle)
    if "jobs" not in plan:
        raise PlanError("plan has no jobs")
    return plan


def rewrites_of(plan):
    pairs = []
    for item in plan.get("pathRewrites") or []:
        old = item.get("old") or ""
        new = item.get("new") or ""
        if old:
            pairs.append((old, new))
            # pyp writes resolved paths: /fastrs/... where the website says
            # /nfs/bartesaghilab/... (a symlink tree). Rewrite both forms. realpath
            # is not strict: it still resolves the symlinked prefix of a source
            # folder that was deleted after the export.
            real = os.path.realpath(old)
            if real != old and all(real != pair[0] for pair in pairs):
                pairs.append((real, new))
    pairs.sort(key=lambda pair: len(pair[0]), reverse=True)
    return pairs


def renames_of(plan):
    pairs = []
    for item in plan.get("renames") or []:
        old = item.get("old") or ""
        new = item.get("new") or ""
        if old and old != new:
            pairs.append((old, new))
    # also honor per-job names so a plan can omit the top-level list
    for job in plan.get("jobs") or []:
        old = job.get("oldDirName") or ""
        new = job.get("newDirName") or ""
        if old and new and old != new and (old, new) not in pairs:
            pairs.append((old, new))
    pairs.sort(key=lambda pair: len(pair[0]), reverse=True)
    return pairs


def apply_pairs(text, pairs):
    for old, new in pairs:
        if old and old in text:
            text = text.replace(old, new)
    return text


def map_name(name, renames):
    return apply_pairs(name, renames)


def map_rel(rel, renames):
    if not rel or rel == ".":
        return ""
    return "/".join(map_name(part, renames) for part in rel.split("/"))


def inside(path, root):
    path = os.path.normpath(path)
    root = os.path.normpath(root)
    return path == root or path.startswith(root + os.sep)


def longest_source(path, sources):
    """sources: list of (src_root, dst_root)."""
    best = None
    best_len = -1
    for src, dst in sources:
        if inside(path, src) and len(src) > best_len:
            best = (src, dst)
            best_len = len(src)
    return best


def light_rules(plan):
    if plan.get("mode") != "light":
        return None
    rules = plan.get("light") or {}
    return {
        "skip_dirs": set(rules.get("skipDirNames") or ["mrc", "swarm"]),
        "skip_prefixes": list(rules.get("skipRelPrefixes") or ["frealign/scratch"]),
        "skip_suffixes": set(s.lower() for s in (rules.get("skipSuffixes") or [
            ".mrc", ".rec", ".ali", ".st", ".tif", ".eer", ".mrcs", ".par",
        ])),
        "include_dirs": set(rules.get("includeDirNames") or ["www", "webp", "pkl", "log", "notes-images"]),
        "include_suffixes": set(s.lower() for s in (rules.get("includeSuffixes") or [
            ".toml", ".micrographs", ".films", ".md", ".pdf", ".webp",
        ])),
        "include_names": set(rules.get("includeNames") or [
            "notes.md", "notes.updated", "notes.pdf", ".pyp_config.toml", "pyp_params.toml",
        ]),
        "include_name_suffixes": tuple(rules.get("includeNameSuffixes") or ["_averages.bin"]),
        "max_bytes": int(rules.get("maxFileBytes") or 64 * 1024 * 1024),
    }


def skip_dir(rel, rules):
    if rules is None or not rel:
        return False
    parts = [part for part in rel.split("/") if part and part != "."]
    if any(part in rules["skip_dirs"] for part in parts):
        return True
    for prefix in rules["skip_prefixes"]:
        if rel == prefix or rel.startswith(prefix + "/"):
            return True
    return False


def include_file(rel, size, rules):
    if rules is None:
        return True
    name = os.path.basename(rel)
    suffix = os.path.splitext(name)[1].lower()
    if suffix in rules["skip_suffixes"]:
        return False
    if name in rules["include_names"] or suffix in rules["include_suffixes"]:
        return True
    if name.endswith(rules["include_name_suffixes"]):
        return True
    parents = rel.split("/")[:-1]
    if any(part in rules["include_dirs"] for part in parents):
        return True
    return size <= rules["max_bytes"]


def should_rewrite(rel, size=0):
    """rel is the path inside the block folder."""
    name = os.path.basename(rel)
    if name in TOML_NAMES or name.endswith(".toml"):
        return True
    # Relion metadata names our files by block folder name (matching_optimisation_set.star,
    # run_optimisation_set.star: ../../<block>/relion/<block>_tomograms.star).
    parts = rel.replace(os.sep, "/").split("/")
    if name.endswith(".star") and "relion" in parts[:-1]:
        return size <= STAR_REWRITE_MAX
    # 3DAVG lists name every sub-volume by absolute path (frealign/<block>_original_volumes.txt,
    # 3DAVG/<block>_iteration_001_volumes.txt, _classes.txt, _alignments_to_reference_0.txt).
    return name.endswith(".txt") and len(parts) >= 2 and parts[-2] in SVA_LIST_DIRS and size <= SVA_LIST_REWRITE_MAX


def copy_regular(src, dst, progress):
    parent = os.path.dirname(dst)
    if parent:
        os.makedirs(parent, exist_ok=True)
    copied = 0
    with open(src, "rb") as inp, open(dst, "wb") as out:
        while True:
            chunk = inp.read(CHUNK)
            if not chunk:
                break
            out.write(chunk)
            copied += len(chunk)
            progress.advance(nbytes=len(chunk))
    try:
        shutil.copystat(src, dst, follow_symlinks=False)
    except OSError:
        pass
    return copied


def retarget_symlink(link_path, target, dst_link, sources, path_rewrites, renames, progress):
    """Like place_symlink, but renames path components under the source root."""
    if os.path.isabs(target):
        resolved = os.path.normpath(target)
    else:
        resolved = os.path.normpath(os.path.join(os.path.dirname(link_path), target))
    match = longest_source(resolved, sources)
    if match is not None:
        src_root, dst_root = match
        rel_inside = os.path.relpath(resolved, src_root)
        rel_inside = map_rel(rel_inside, renames)
        new_abs = os.path.normpath(os.path.join(dst_root, rel_inside)) if rel_inside else dst_root
        link_target = os.path.relpath(new_abs, os.path.dirname(dst_link) or ".")
    else:
        # A link out to a block that was not copied. When the new folder sits
        # next to the old one, the original relative target still resolves, and
        # previews keep working the same way they do on the source block.
        owner = None
        for src_root, dst_root in sources:
            if inside(link_path, src_root):
                owner = (src_root, dst_root)
                break
        if owner is not None and not os.path.isabs(target) and os.path.dirname(owner[0]) == os.path.dirname(owner[1]):
            link_target = target
        else:
            link_target = apply_pairs(resolved, path_rewrites)
    parent = os.path.dirname(dst_link)
    if parent:
        os.makedirs(parent, exist_ok=True)
    if os.path.lexists(dst_link):
        os.unlink(dst_link)
    os.symlink(link_target, dst_link)
    progress.advance(files=1, message=os.path.basename(dst_link))


NOTE_FILES = {"notes.md", "notes.updated", "notes.pdf"}


def notes_are_blank(src_root):
    """An empty or missing notes.md is not notes. Sidecars should not be copied either."""
    path = os.path.join(src_root, "notes.md")
    if os.path.islink(path) or not os.path.isfile(path):
        return True
    try:
        with open(path, "r", encoding="utf-8", errors="replace") as handle:
            return not handle.read().strip()
    except OSError:
        return True


def walk_selected(src_root, rules):
    """Yield (abs_path, rel, kind) for entries the plan keeps. kind is dir|file|link."""
    if not os.path.isdir(src_root):
        return
    blank_notes = notes_are_blank(src_root)
    stack = [("", src_root)]
    while stack:
        rel, abs_path = stack.pop()
        try:
            names = os.listdir(abs_path)
        except OSError:
            continue
        for name in names:
            child_rel = name if not rel else rel + "/" + name
            child_abs = os.path.join(abs_path, name)
            try:
                info = os.lstat(child_abs)
            except OSError:
                continue
            mode = info.st_mode
            # www/ is rebuilt by the website from the real preview files.
            if child_rel == "www" or child_rel.startswith("www/"):
                continue
            # swarm/ holds the command lists of past launches, full of the old
            # block's paths. pyp writes them again on the next run, and makes them
            # owner-only, so a copy by any other user cannot even read them.
            if child_rel == "swarm" or child_rel.startswith("swarm/"):
                continue
            # A block with no note text should not gain a notes icon from an empty file.
            if blank_notes and (
                child_rel in NOTE_FILES
                or child_rel == "notes-images"
                or child_rel.startswith("notes-images/")
            ):
                continue
            if stat.S_ISLNK(mode):
                yield child_abs, child_rel, "link", info.st_size
            elif stat.S_ISDIR(mode):
                if skip_dir(child_rel, rules):
                    continue
                yield child_abs, child_rel, "dir", 0
                stack.append((child_rel, child_abs))
            elif stat.S_ISREG(mode):
                if include_file(child_rel, info.st_size, rules):
                    yield child_abs, child_rel, "file", info.st_size


def count_tree(src, rules, progress):
    files = 0
    total = 0
    for _abs, _rel, kind, size in walk_selected(src, rules):
        if kind == "dir":
            continue
        files += 1
        if kind == "file":
            total += size
    progress.files_total += files
    progress.bytes_total += total


def copy_tree(src, dst, rules, sources, path_rewrites, renames, progress):
    if not os.path.isdir(src):
        raise PlanError("source directory does not exist: %s" % src)
    os.makedirs(dst, exist_ok=True)
    # directories first so files have a parent. walk_selected is depth-agnostic
    # but yields a directory before its children because children are pushed after.
    pending = []
    for abs_path, rel, kind, size in walk_selected(src, rules):
        pending.append((abs_path, rel, kind, size))
    for abs_path, rel, kind, size in pending:
        dest_rel = map_rel(rel, renames)
        dest = os.path.join(dst, dest_rel) if dest_rel else dst
        if kind == "dir":
            os.makedirs(dest, exist_ok=True)
            continue
        if kind == "link":
            try:
                target = os.readlink(abs_path)
            except OSError as exc:
                raise PlanError("cannot read symlink %s: %s" % (abs_path, exc))
            retarget_symlink(abs_path, target, dest, sources, path_rewrites, renames, progress)
            continue
        copy_regular(abs_path, dest, progress)
        progress.advance(files=1, message=os.path.basename(dest))
        if should_rewrite(dest_rel, size):
            rewrite_text(dest, path_rewrites, renames)
    # www/ is a generated thumbnail cache. A copy of it can be newer than the
    # real preview and hide it, or be a placeholder from before the files arrived.
    www = os.path.join(dst, "www")
    if os.path.isdir(www) and not os.path.islink(www):
        shutil.rmtree(www, ignore_errors=True)


def rewrite_text(path, path_rewrites, renames):
    # newline="" keeps every byte but the renamed text (CRLF, a lone CR).
    try:
        with open(path, "r", encoding="utf-8", errors="surrogateescape", newline="") as handle:
            text = handle.read()
    except OSError:
        return
    rewritten = apply_pairs(apply_pairs(text, path_rewrites), renames)
    if rewritten == text:
        return
    partial = path + ".partial"
    with open(partial, "w", encoding="utf-8", errors="surrogateescape", newline="") as handle:
        handle.write(rewritten)
    shutil.copystat(path, partial, follow_symlinks=False)
    os.replace(partial, path)


def pbzip_threads():
    """Same cap as pyp's pbzip2 helpers: past 7 threads the compressor gets slower."""
    raw = (os.environ.get("SLURM_CPUS_PER_TASK") or "").strip()
    try:
        threads = int(raw) if raw else (os.cpu_count() or 1)
    except ValueError:
        threads = os.cpu_count() or 1
    if threads < 1:
        threads = 1
    return 7 if threads > 7 else threads


def pbzip2_cmd(*args):
    """pbzip2 from the PYP container, so every site compresses with the same binary."""
    sif = os.environ.get("NEXTPYP_PYP_SIF") or ""
    if not sif or not os.path.isfile(sif):
        raise PlanError(
            "NEXTPYP_PYP_SIF is not a PYP container. "
            "Bundle archives are compressed with that container's pbzip2."
        )
    return ["apptainer", "--quiet", "exec", "--no-home", sif, "pbzip2"] + list(args)


def is_bzip2(path):
    try:
        with open(path, "rb") as handle:
            return handle.read(3) == b"BZh"
    except OSError:
        return False


def open_pbzip2_stream(path, on_bytes=None):
    """Decompress a pbzip2 archive to a pipe. The caller waits on the process.

    on_bytes, when set, is called with how many compressed bytes have been
    handed to pbzip2. A thread feeds the file so the read can be counted;
    pbzip2 otherwise reads the descriptor itself and the parent never sees it.
    """
    source = open(path, "rb")
    err = tempfile.TemporaryFile()
    stdin = subprocess.PIPE if on_bytes is not None else source
    try:
        proc = subprocess.Popen(
            pbzip2_cmd("-dc", "-p%d" % pbzip_threads()),
            stdin=stdin,
            stdout=subprocess.PIPE,
            stderr=err,
        )
    except Exception:
        source.close()
        err.close()
        raise
    proc._nextpyp_source = source
    proc._nextpyp_err = err
    if on_bytes is None:
        return proc

    def pump():
        try:
            done = 0
            while True:
                chunk = source.read(CHUNK)
                if not chunk:
                    break
                proc.stdin.write(chunk)
                done += len(chunk)
                on_bytes(done)
            proc.stdin.close()
        except Exception:
            try:
                if proc.stdin is not None and not proc.stdin.closed:
                    proc.stdin.close()
            except Exception:
                pass
        finally:
            try:
                source.close()
            except Exception:
                pass

    thread = threading.Thread(target=pump, name="nextpyp-pbzip2", daemon=True)
    thread.start()
    proc._nextpyp_pump = thread
    return proc


def pbzip2_error_text(proc):
    err = getattr(proc, "_nextpyp_err", None)
    if err is None:
        return ""
    try:
        err.seek(0)
        text = err.read().decode("utf-8", "replace").strip()
    except Exception:
        text = ""
    finally:
        try:
            err.close()
        except Exception:
            pass
        proc._nextpyp_err = None
    if len(text) > 4000:
        text = text[-4000:]
    return text


def close_pbzip2(proc):
    pump = getattr(proc, "_nextpyp_pump", None)
    if pump is not None:
        pump.join(timeout=30)
        if pump.is_alive() and proc.stdin is not None and not proc.stdin.closed:
            try:
                proc.stdin.close()
            except Exception:
                pass
            pump.join(timeout=5)
    source = getattr(proc, "_nextpyp_source", None)
    if source is not None and not source.closed:
        source.close()


def finish_pbzip2(proc):
    try:
        code = proc.wait()
    finally:
        close_pbzip2(proc)
    if code != 0:
        detail = pbzip2_error_text(proc)
        if detail:
            raise PlanError("pbzip2 failed (%s)\n%s" % (code, detail))
        raise PlanError("pbzip2 failed (%s)" % code)
    pbzip2_error_text(proc)


def member_is_safe(member, dest):
    dest_abs = os.path.abspath(dest)
    target = os.path.abspath(os.path.join(dest_abs, member.name))
    if target != dest_abs and not target.startswith(dest_abs + os.sep):
        raise PlanError("archive member escapes destination: %s" % member.name)


class CountingReader(object):
    """File object that reports how far a sequential read has reached."""

    def __init__(self, path, on_bytes):
        self._file = open(path, "rb")
        self._on_bytes = on_bytes

    def read(self, size=-1):
        data = self._file.read(size)
        self._on_bytes(self._file.tell())
        return data

    def seek(self, offset, whence=os.SEEK_SET):
        return self._file.seek(offset, whence)

    def tell(self):
        return self._file.tell()

    def close(self):
        self._file.close()

    @property
    def closed(self):
        return self._file.closed


def extract_member(archive, member, dest):
    try:
        archive.extract(member, dest, set_attrs=False, filter="fully_trusted")
    except TypeError:
        # Python before 3.12 has no filter argument.
        archive.extract(member, dest, set_attrs=False)


def extract_tar(tar_path, dest, progress):
    progress.set_phase("unpacking", tar_path)
    os.makedirs(dest, exist_ok=True)
    archive_bytes = os.path.getsize(tar_path)
    compressed = is_bzip2(tar_path)
    reader = None
    proc = None
    if compressed:
        proc = open_pbzip2_stream(
            tar_path,
            on_bytes=lambda done: progress.bar("Unpacking", done, archive_bytes),
        )
        archive = tarfile.open(fileobj=proc.stdout, mode="r|")
    else:
        reader = CountingReader(
            tar_path,
            lambda done: progress.bar("Unpacking", done, archive_bytes),
        )
        archive = tarfile.open(name=tar_path, mode="r", fileobj=reader)
    try:
        for member in archive:
            member_is_safe(member, dest)
            extract_member(archive, member, dest)
            size = member.size if member.isfile() else 0
            progress.files_done += 1
            progress.files_total = progress.files_done
            progress.bytes_done += size
            progress.bytes_total = progress.bytes_done
            progress.message = member.name
            progress.write()
    finally:
        archive.close()
        if reader is not None:
            reader.close()
        if proc is not None:
            if proc.stdout is not None:
                proc.stdout.close()
            finish_pbzip2(proc)
    progress.bar("Unpacking", archive_bytes, archive_bytes, force=True)
    progress.write(force=True)


def pack_tar(bundle_dir, tar_path, tar_root, progress):
    # Zero these before the phase line, or the bar paints the copy that just
    # finished as if it were the pack.
    progress.bytes_done = 0
    progress.files_done = 0
    progress.bytes_total = 0
    progress.files_total = 0
    progress.set_phase("packing", tar_path)
    parent = os.path.dirname(tar_path)
    if parent:
        os.makedirs(parent, exist_ok=True)
    root_name = tar_root or os.path.basename(bundle_dir.rstrip("/"))
    files = []
    for dirpath, dirnames, filenames in os.walk(bundle_dir):
        dirnames[:] = [name for name in dirnames if name != "staging"]
        for name in filenames:
            if name in ("plan.json", "progress.json", "nextpyp_bundle.py"):
                continue
            full = os.path.join(dirpath, name)
            try:
                info = os.lstat(full)
            except OSError:
                continue
            rel = os.path.relpath(full, bundle_dir)
            files.append((full, rel, info.st_size if stat.S_ISREG(info.st_mode) else 0))
            progress.files_total += 1
            progress.bytes_total += info.st_size if stat.S_ISREG(info.st_mode) else 0
    # directories and symlinks too, via tarfile.add of the tree with a filter
    progress.write(force=True)
    tmp = tar_path + ".partial"
    if os.path.exists(tmp):
        os.remove(tmp)

    def tar_filter(info):
        rel = info.name[len(root_name):].lstrip("/") if info.name.startswith(root_name) else info.name
        base = os.path.basename(rel)
        if rel == "staging" or rel.startswith("staging/") or "/staging/" in rel:
            return None
        if base in ("plan.json", "progress.json", "nextpyp_bundle.py"):
            return None
        return info

    # Stream an uncompressed tar into pbzip2. Do not pass -h / --dereference:
    # symlinks in the bundle must stay symlinks. Thread cap matches pyp.
    out = open(tmp, "wb")
    err = tempfile.TemporaryFile()
    proc = subprocess.Popen(
        pbzip2_cmd("-c", "-p%d" % pbzip_threads()),
        stdin=subprocess.PIPE,
        stdout=out,
        stderr=err,
    )
    proc._nextpyp_err = err
    failed = True
    try:
        with tarfile.open(fileobj=proc.stdin, mode="w|") as archive:
            # manifest first so importers can read it without scanning the archive
            manifest = os.path.join(bundle_dir, "manifest.json")
            if os.path.isfile(manifest):
                archive.add(manifest, arcname=root_name + "/manifest.json", recursive=False)
            for full, rel, size in files:
                if rel == "manifest.json":
                    progress.advance(files=1, nbytes=size)
                    continue
                archive.add(full, arcname=root_name + "/" + rel, recursive=False, filter=tar_filter)
                progress.advance(files=1, nbytes=size, message=rel)
            # symlinks and empty directories are not in `files`
            for dirpath, dirnames, filenames in os.walk(bundle_dir, followlinks=False):
                dirnames[:] = [name for name in dirnames if name != "staging"]
                rel_dir = os.path.relpath(dirpath, bundle_dir)
                if rel_dir == ".":
                    rel_dir = ""
                for name in os.listdir(dirpath):
                    full = os.path.join(dirpath, name)
                    rel = name if not rel_dir else rel_dir + "/" + name
                    if os.path.isdir(full) and not os.path.islink(full):
                        archive.add(full, arcname=root_name + "/" + rel, recursive=False, filter=tar_filter)
                        continue
                    if os.path.islink(full):
                        archive.add(full, arcname=root_name + "/" + rel, recursive=False, filter=tar_filter)
        # tarfile does not close a file object it did not open, so pbzip2
        # would wait forever for EOF if we left this pipe open.
        if proc.stdin is not None and not proc.stdin.closed:
            proc.stdin.close()
        code = proc.wait()
        if code != 0:
            detail = pbzip2_error_text(proc)
            if detail:
                raise PlanError("pbzip2 failed (%s)\n%s" % (code, detail))
            raise PlanError("pbzip2 failed (%s)" % code)
        pbzip2_error_text(proc)
        failed = False
    finally:
        if proc.stdin is not None and not proc.stdin.closed:
            try:
                proc.stdin.close()
            except OSError:
                pass
        out.close()
        if proc.poll() is None:
            proc.kill()
            proc.wait()
        if getattr(proc, "_nextpyp_err", None) is not None:
            pbzip2_error_text(proc)
        if failed and os.path.exists(tmp):
            os.remove(tmp)
    os.replace(tmp, tar_path)
    progress.write(force=True)


def run_plan(plan, progress):
    progress.log("mode %s" % (plan.get("mode") or "full"))
    job_count = len(plan.get("jobs") or [])
    progress.log("%s block(s)" % job_count)
    if plan.get("extractTar"):
        progress.log("unpack %s" % plan.get("extractTar"))
    if plan.get("tarPath"):
        progress.log("pack %s" % plan.get("tarPath"))
    rules = light_rules(plan)
    path_rewrites = rewrites_of(plan)
    renames = renames_of(plan)
    tar_to_extract = plan.get("extractTar")
    extract_dir = plan.get("extractDir")
    if tar_to_extract:
        extract_tar(tar_to_extract, extract_dir or os.path.dirname(tar_to_extract), progress)
        # counting starts over for the copy
        progress.bytes_done = 0
        progress.files_done = 0
        progress.bytes_total = 0
        progress.files_total = 0

    jobs = plan.get("jobs") or []
    progress.set_phase("scanning", "Measuring files")
    sources = []
    for job in jobs:
        src = job.get("src")
        dst = job.get("dst")
        if not src or not dst:
            raise PlanError("each job needs src and dst")
        src = os.path.abspath(src)
        dst = os.path.abspath(dst)
        job["src"] = src
        job["dst"] = dst
        sources.append((src, dst))
        if os.path.isdir(src):
            count_tree(src, rules, progress)
    progress.write(force=True)

    progress.set_phase("copying", "Copying files")
    for job in jobs:
        if not os.path.isdir(job["src"]):
            # a block that never wrote a directory still exports its metadata
            progress.message = "no files in %s" % job["src"]
            progress.write(force=True)
            continue
        copy_tree(job["src"], job["dst"], rules, sources, path_rewrites, renames, progress)
    progress.write(force=True)

    tar_path = plan.get("tarPath")
    if tar_path:
        bundle = plan.get("bundleDir")
        if not bundle:
            raise PlanError("tarPath set without bundleDir")
        pack_tar(bundle, tar_path, plan.get("tarRoot"), progress)
        if plan.get("removeAfterTar"):
            shutil.rmtree(plan["removeAfterTar"], ignore_errors=True)

    progress.set_phase("done", "Finished")
    progress.write(force=True)


def print_manifest(path):
    if os.path.isdir(path):
        manifest = os.path.join(path, "manifest.json")
        with open(manifest, "r", encoding="utf-8") as handle:
            sys.stdout.write(handle.read())
        return
    if not os.path.isfile(path):
        raise PlanError("not a bundle: %s" % path)
    compressed = is_bzip2(path)
    proc = open_pbzip2_stream(path) if compressed else None
    if proc is not None:
        archive = tarfile.open(fileobj=proc.stdout, mode="r|")
    else:
        archive = tarfile.open(path, "r")
    found = False
    try:
        for member in archive:
            if member.name.endswith("/manifest.json") or member.name == "manifest.json":
                extracted = archive.extractfile(member)
                if extracted is None:
                    break
                sys.stdout.write(extracted.read().decode("utf-8"))
                found = True
                return
    finally:
        archive.close()
        if proc is not None:
            if proc.stdout is not None:
                proc.stdout.close()
            # Stopped after the leading manifest, so pbzip2 is closed early on purpose.
            if found:
                if proc.poll() is None:
                    proc.kill()
                proc.wait()
                close_pbzip2(proc)
                pbzip2_error_text(proc)
            else:
                finish_pbzip2(proc)
    raise PlanError("manifest.json not found in %s" % path)


def main(argv):
    parser = argparse.ArgumentParser(description="Copy or pack a nextPYP bundle")
    parser.add_argument("--plan", help="plan JSON written by the website")
    parser.add_argument("--progress", help="progress JSON to update")
    parser.add_argument("--print-manifest", help="print manifest.json from a bundle directory or tar")
    args = parser.parse_args(argv)
    if args.print_manifest:
        try:
            print_manifest(args.print_manifest)
        except Exception as exc:  # noqa: BLE001 - report and exit non-zero
            sys.stderr.write(str(exc) + "\n")
            return 1
        return 0
    if not args.plan or not args.progress:
        parser.error("--plan and --progress are required")
    log_assigned_resources()
    progress = Progress(args.progress)
    try:
        plan = load_plan(args.plan)
        run_plan(plan, progress)
    except Exception as exc:  # noqa: BLE001 - the website reads the progress file
        progress.error = str(exc)
        progress.message = str(exc)
        progress.log("failed: %s" % exc, level=LOG_ERROR)
        progress.set_phase("failed", str(exc))
        traceback.print_exc()
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
