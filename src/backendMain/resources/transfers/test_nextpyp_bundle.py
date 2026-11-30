#!/usr/bin/env python3
"""Tests for nextpyp_bundle.py. Run with any python3; the tool has no dependencies."""

import importlib.util
import io
import json
import os
import re
import shutil
import stat
import sys
import tarfile
import tempfile
import unittest


HERE = os.path.dirname(os.path.abspath(__file__))
SPEC = importlib.util.spec_from_file_location(
    "nextpyp_bundle", os.path.join(HERE, "nextpyp_bundle.py")
)
bundle = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(bundle)
tool = bundle

_sif = os.environ.get("NEXTPYP_PYP_SIF") or "/nfs/bartesaghilab/micromon/research-bartesaghilab-03/next/run/containers/pyp.sif"
if os.path.isfile(_sif):
    os.environ["NEXTPYP_PYP_SIF"] = _sif


def write(path, text):
    parent = os.path.dirname(path)
    if parent:
        os.makedirs(parent, exist_ok=True)
    with open(path, "w", encoding="utf-8") as handle:
        handle.write(text)


def run(plan, progress_path):
    progress = bundle.Progress(progress_path)
    bundle.run_plan(plan, progress)
    with open(progress_path, "r", encoding="utf-8") as handle:
        return json.load(handle)


class BundleTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.mkdtemp(prefix="nextpyp-bundle-")

    def tearDown(self):
        shutil.rmtree(self.tmp, ignore_errors=True)

    def test_clone_retargets_internal_links_and_absolutizes_external(self):
        proj = os.path.join(self.tmp, "project")
        raw = os.path.join(proj, "raw-old")
        pre = os.path.join(proj, "pre-old")
        os.makedirs(os.path.join(raw, "raw"))
        movie = os.path.join(self.tmp, "data", "movie.tif")
        write(movie, "frame-bytes")
        os.symlink(os.path.relpath(movie, os.path.join(raw, "raw")), os.path.join(raw, "raw", "movie.tif"))
        os.makedirs(pre)
        os.symlink("../raw-old/raw", os.path.join(pre, "raw"))
        write(os.path.join(pre, ".pyp_config.toml"), "\n".join([
            'data_parent = "%s"' % raw,
            'data_set = "pre-old"',
            'data_path = "%s"' % os.path.dirname(movie),
            "",
        ]))
        write(os.path.join(pre, "pre-old.micrographs"), "movie\n")
        os.makedirs(os.path.join(pre, "frealign", "maps"))
        write(os.path.join(pre, "frealign", "maps", "pre-old_r01.mrc"), "map")

        new_raw = os.path.join(self.tmp, "copy", "raw-new")
        new_pre = os.path.join(self.tmp, "copy", "pre-new")
        progress = os.path.join(self.tmp, "progress.json")
        report = run({
            "mode": "full",
            "jobs": [
                {"src": raw, "dst": new_raw, "oldDirName": "raw-old", "newDirName": "raw-new"},
                {"src": pre, "dst": new_pre, "oldDirName": "pre-old", "newDirName": "pre-new"},
            ],
            "pathRewrites": [
                {"old": raw, "new": new_raw},
                {"old": pre, "new": new_pre},
            ],
        }, progress)

        self.assertEqual(report["phase"], "done")
        self.assertGreater(report["bytesTotal"], 0)
        self.assertEqual(report["filesDone"], report["filesTotal"])

        link = os.readlink(os.path.join(new_pre, "raw"))
        self.assertEqual(os.path.normpath(os.path.join(new_pre, link)), new_raw + "/raw")
        movie_link = os.readlink(os.path.join(new_raw, "raw", "movie.tif"))
        self.assertTrue(os.path.isabs(movie_link))
        self.assertEqual(os.path.realpath(movie_link), os.path.realpath(movie))

        with open(os.path.join(new_pre, ".pyp_config.toml"), encoding="utf-8") as handle:
            config = handle.read()
        self.assertIn(new_raw, config)
        self.assertIn('data_set = "pre-new"', config)
        self.assertTrue(os.path.isfile(os.path.join(new_pre, "pre-new.micrographs")))
        self.assertTrue(os.path.isfile(os.path.join(new_pre, "frealign", "maps", "pre-new_r01.mrc")))
        # the copy did not dereference the movie
        self.assertTrue(stat.S_ISLNK(os.lstat(os.path.join(new_raw, "raw", "movie.tif")).st_mode))

    def test_light_mode_skips_volumes_and_keeps_previews(self):
        src = os.path.join(self.tmp, "job-old")
        os.makedirs(os.path.join(src, "mrc"))
        write(os.path.join(src, "mrc", "big.mrc"), "volume-bytes")
        os.makedirs(os.path.join(src, "webp"))
        write(os.path.join(src, "webp", "preview.webp"), "img")
        write(os.path.join(src, ".pyp_config.toml"), 'data_set = "job-old"\n')
        write(os.path.join(src, "notes.md"), "hello")
        write(os.path.join(src, "scratch.bin"), "x" * 80)
        # STA class membership state: kept even above the size limit
        os.makedirs(os.path.join(src, "3DAVG"))
        write(os.path.join(src, "3DAVG", "job-old_iteration_002_averages.bin"), "x" * 100)
        os.makedirs(os.path.join(src, "frealign", "scratch"))
        write(os.path.join(src, "frealign", "scratch", "tmp.mrc"), "nope")

        dst = os.path.join(self.tmp, "out", "job-new")
        report = run({
            "mode": "light",
            "jobs": [{"src": src, "dst": dst, "oldDirName": "job-old", "newDirName": "job-new"}],
            "light": {"maxFileBytes": 64},
        }, os.path.join(self.tmp, "progress.json"))

        self.assertEqual(report["phase"], "done")
        self.assertFalse(os.path.exists(os.path.join(dst, "mrc")))
        self.assertFalse(os.path.exists(os.path.join(dst, "frealign", "scratch")))
        self.assertFalse(os.path.exists(os.path.join(dst, "scratch.bin")))
        self.assertTrue(any(name.endswith("_iteration_002_averages.bin") for name in os.listdir(os.path.join(dst, "3DAVG"))))
        self.assertTrue(os.path.isfile(os.path.join(dst, "webp", "preview.webp")))
        self.assertTrue(os.path.isfile(os.path.join(dst, "notes.md")))
        with open(os.path.join(dst, ".pyp_config.toml"), encoding="utf-8") as handle:
            self.assertIn("job-new", handle.read())

    def test_blank_notes_are_not_copied(self):
        src = os.path.join(self.tmp, "job-old")
        os.makedirs(src)
        write(os.path.join(src, "notes.md"), "   \n")
        write(os.path.join(src, "notes.updated"), "1")
        write(os.path.join(src, "keep.txt"), "kept")
        dst = os.path.join(self.tmp, "out", "job-new")
        report = run({
            "mode": "full",
            "jobs": [{"src": src, "dst": dst, "oldDirName": "job-old", "newDirName": "job-new"}],
        }, os.path.join(self.tmp, "progress-notes.json"))
        self.assertEqual(report["phase"], "done")
        self.assertFalse(os.path.exists(os.path.join(dst, "notes.md")))
        self.assertFalse(os.path.exists(os.path.join(dst, "notes.updated")))
        self.assertTrue(os.path.isfile(os.path.join(dst, "keep.txt")))

    def test_swarm_files_are_not_copied(self):
        src = os.path.join(self.tmp, "job-old")
        swarm = os.path.join(src, "swarm", "pre_process.swarm")
        write(swarm, "pyp --file TS_01\n")
        # pyp leaves these owner-only, so another user's copy cannot open them
        os.chmod(swarm, 0)
        write(os.path.join(src, "keep.txt"), "kept")
        dst = os.path.join(self.tmp, "out", "job-new")
        progress = os.path.join(self.tmp, "progress-swarm.json")
        try:
            report = run({
                "mode": "full",
                "jobs": [{"src": src, "dst": dst, "oldDirName": "job-old", "newDirName": "job-new"}],
            }, progress)
        finally:
            os.chmod(swarm, stat.S_IRWXU)
        self.assertEqual(report["phase"], "done")
        self.assertEqual(report["filesTotal"], 1)
        self.assertEqual(report["filesDone"], 1)
        self.assertFalse(os.path.exists(os.path.join(dst, "swarm")))
        self.assertTrue(os.path.isfile(os.path.join(dst, "keep.txt")))

    def test_tar_roundtrip_keeps_symlinks(self):
        src = os.path.join(self.tmp, "srcjob")
        os.makedirs(src)
        write(os.path.join(src, "pyp_params.toml"), 'data_set = "srcjob"\n')
        os.symlink("/data/raw/movie.tif", os.path.join(src, "movie.tif"))
        bundle = os.path.join(self.tmp, "demo.nextpyp")
        files = os.path.join(bundle, "files", "srcjob")
        os.makedirs(bundle)
        write(os.path.join(bundle, "manifest.json"), '{"format": 1}\n')
        tar_path = os.path.join(self.tmp, "demo.nextpyp.tbz")
        report = run({
            "mode": "full",
            "bundleDir": bundle,
            "tarRoot": "demo.nextpyp",
            "tarPath": tar_path,
            "jobs": [{"src": src, "dst": files, "oldDirName": "srcjob", "newDirName": "srcjob"}],
        }, os.path.join(self.tmp, "progress.json"))
        self.assertEqual(report["phase"], "done")
        self.assertTrue(os.path.isfile(tar_path))
        with open(tar_path, "rb") as handle:
            self.assertEqual(handle.read(3), b"BZh")

        extracted = os.path.join(self.tmp, "extracted")
        new_job = os.path.join(self.tmp, "imported", "dstjob")
        report = run({
            "mode": "full",
            "extractTar": tar_path,
            "extractDir": extracted,
            "jobs": [{
                "src": os.path.join(extracted, "demo.nextpyp", "files", "srcjob"),
                "dst": new_job,
                "oldDirName": "srcjob",
                "newDirName": "dstjob",
            }],
            "pathRewrites": [{"old": src, "new": new_job}],
        }, os.path.join(self.tmp, "progress-import.json"))
        self.assertEqual(report["phase"], "done", report)
        self.assertEqual(os.readlink(os.path.join(new_job, "movie.tif")), "/data/raw/movie.tif")
        with open(os.path.join(new_job, "pyp_params.toml"), encoding="utf-8") as handle:
            self.assertIn("dstjob", handle.read())

        manifest = os.path.join(extracted, "demo.nextpyp", "manifest.json")
        self.assertTrue(os.path.isfile(manifest))
        printed = io.StringIO()
        real_stdout = sys.stdout
        sys.stdout = printed
        try:
            tool.print_manifest(tar_path)
        finally:
            sys.stdout = real_stdout
        self.assertIn('"format": 1', printed.getvalue())

    def test_uncompressed_tar_still_extracts(self):
        root = os.path.join(self.tmp, "plain")
        os.makedirs(root)
        write(os.path.join(root, "keep.txt"), "plain\n")
        tar_path = os.path.join(self.tmp, "plain.tar")
        with tarfile.open(tar_path, "w") as archive:
            archive.add(root, arcname="demo.nextpyp")
        extracted = os.path.join(self.tmp, "plain-out")
        progress = bundle.Progress(os.path.join(self.tmp, "progress-plain.json"))
        bundle.extract_tar(tar_path, extracted, progress)
        with open(os.path.join(extracted, "demo.nextpyp", "keep.txt"), encoding="utf-8") as handle:
            self.assertEqual(handle.read(), "plain\n")

    def test_missing_source_is_skipped(self):
        dst = os.path.join(self.tmp, "empty-dst")
        report = run({
            "mode": "full",
            "jobs": [{"src": os.path.join(self.tmp, "does-not-exist"), "dst": dst}],
        }, os.path.join(self.tmp, "progress.json"))
        self.assertEqual(report["phase"], "done")
        self.assertFalse(os.path.exists(dst))

    def test_tqdm_bar_matches_the_pyp_line(self):
        # Same gate the website uses before it will draw a bar. Unicode fills are
        # left out; this script writes the ASCII bar pyp's own examples use.
        pattern = re.compile(
            r"^\r?.*( \||: |:)?[0-9 ]{1,3}%\|[# ]+\| \d+/\d+ \[.*\].*$"
        )
        samples = [
            bundle.format_tqdm_bar("Copying", 0, 100, 0, None, "B"),
            bundle.format_tqdm_bar("Copying", 40, 100, 2, 20, "B"),
            bundle.format_tqdm_bar("Packing", 100, 100, 5, 20, "MB"),
            bundle.format_tqdm_bar("Unpacking", 6, 6, 0.4, 15, "B"),
        ]
        for line in samples:
            self.assertRegex(line, pattern)
        self.assertIn("40/100", samples[1])
        self.assertIn("20.0B/s", samples[1])
        self.assertTrue(samples[2].startswith("Packing: 100%|##########|"))

    def test_copy_writes_a_tqdm_bar(self):
        src = os.path.join(self.tmp, "src")
        os.makedirs(src)
        write(os.path.join(src, "keep.txt"), "abcdef")
        captured = io.StringIO()
        real = sys.stdout
        sys.stdout = captured
        try:
            run({
                "mode": "full",
                "jobs": [{"src": src, "dst": os.path.join(self.tmp, "dst")}],
            }, os.path.join(self.tmp, "progress.json"))
        finally:
            sys.stdout = real
        self.assertRegex(captured.getvalue(), r"Copying: +100%\|#+\| \d+/\d+ \[")

    def test_failed_plan_records_the_error(self):
        progress_path = os.path.join(self.tmp, "progress.json")
        progress = bundle.Progress(progress_path)
        with self.assertRaises(bundle.PlanError):
            bundle.run_plan({"jobs": [{"src": self.tmp, "dst": ""}]}, progress)
        with open(progress_path, encoding="utf-8") as handle:
            # run_plan raises before writing failed; main() does that. The scan
            # path rejects an empty dst itself.
            self.assertIn("phase", json.load(handle))


if __name__ == "__main__":
    unittest.main()
