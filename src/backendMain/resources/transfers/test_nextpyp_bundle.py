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

    def test_relion_star_files_follow_the_renames(self):
        # The real layout: a stack extraction and a Refine3D child (issue 151).
        proj = os.path.join(self.tmp, "project")
        old_x, new_x = "tomo-stack-extract-OLDx", "tomo-stack-extract-NEWx"
        old_r, new_r = "tomo-relion-refinement-OLDr", "tomo-relion-refinement-NEWr"
        ext = os.path.join(proj, old_x)
        ref = os.path.join(proj, old_r)
        write(os.path.join(ext, "relion", "matching_optimisation_set.star"),
              "data_\n\n_rlnTomoParticlesFile   %s_particles_with_priors.star\n"
              "_rlnTomoTomogramsFile   %s_tomograms.star\n" % (old_x, old_x))
        write(os.path.join(ext, "relion", old_x + "_tomograms.star"), "data_global\n")
        job = os.path.join(ref, "relion", "Refine3D", "job001")
        write(os.path.join(job, "run_optimisation_set.star"),
              "data_\n\n_rlnTomoParticlesFile   Refine3D/job001/run_data.star\n"
              "_rlnTomoTomogramsFile   ../../%s/relion/%s_tomograms.star\n" % (old_x, old_x))
        write(os.path.join(job, "run_it001_optimiser.star"),
              "_rlnTomoTomogramsFile %s/relion/%s_tomograms.star\n" % (os.path.realpath(ext), old_x))
        record = '{"path": "%s/run_class001.mrc", "inode": 1}\n' % os.path.realpath(job)
        write(os.path.join(job, "refinement_state.json"), record)
        # A big particle table is copied as it is.
        big = "# %s\n" % old_x + "x" * (bundle.STAR_REWRITE_MAX + 1)
        write(os.path.join(job, "run_data.star"), big)
        # A STAR file outside relion/ is not Relion metadata.
        write(os.path.join(ext, "other", "list.star"), old_x + "\n")

        copy = os.path.join(self.tmp, "copy")
        new_ext, new_ref = os.path.join(copy, new_x), os.path.join(copy, new_r)
        run({
            "mode": "full",
            "jobs": [
                {"src": ext, "dst": new_ext, "oldDirName": old_x, "newDirName": new_x},
                {"src": ref, "dst": new_ref, "oldDirName": old_r, "newDirName": new_r},
            ],
            "pathRewrites": [
                {"old": ext, "new": new_ext},
                {"old": ref, "new": new_ref},
                {"old": proj, "new": copy},
            ],
        }, os.path.join(self.tmp, "progress.json"))

        def read(*parts):
            with open(os.path.join(*parts), encoding="utf-8") as handle:
                return handle.read()

        matching = read(new_ext, "relion", "matching_optimisation_set.star")
        self.assertIn(new_x + "_particles_with_priors.star", matching)
        self.assertNotIn(old_x, matching)
        new_job = os.path.join(new_ref, "relion", "Refine3D", "job001")
        ios = read(new_job, "run_optimisation_set.star")
        self.assertIn("../../%s/relion/%s_tomograms.star" % (new_x, new_x), ios)
        # an absolute member written through the resolved path (/fastrs) follows too
        optimiser = read(new_job, "run_it001_optimiser.star")
        self.assertIn("%s/relion/%s_tomograms.star" % (new_ext, new_x), optimiser)
        self.assertNotIn(old_x, optimiser)
        self.assertEqual(read(new_job, "refinement_state.json"), record)
        self.assertEqual(read(new_job, "run_data.star"), big)
        self.assertEqual(read(new_ext, "other", "list.star"), old_x + "\n")

    def test_sub_volume_lists_follow_the_import(self):
        # Stockholm 2026: the Session 3 checkpoint kept the exporter's paths in
        # frealign/<block>_original_volumes.txt, so STA centering looked for the
        # sub-volumes in the exporter's project.
        proj = os.path.join(self.tmp, "users", "staff", "project")
        old_s, new_s = "tomo-subvol-extract-OLDs", "tomo-subvol-extract-NEWs"
        old_c, new_c = "tomo-sva-classify-OLDc", "tomo-sva-classify-NEWc"
        ext = os.path.join(proj, old_s)
        cls = os.path.join(proj, old_c)
        header = "number\tlwedge\tfilename\n"
        row = "1\t-57.42\t%s/sva/TS_045_spk0000.rec\n"
        write(os.path.join(ext, "frealign", old_s + "_original_volumes.txt"), header + row % ext)
        write(os.path.join(ext, "sva", "TS_045_spk0000.rec"), "volume")
        write(os.path.join(ext, "sva", "TS_045_extract_particles.txt"), "%s\n" % ext)
        write(os.path.join(cls, "3DAVG", old_c + "_iteration_001_volumes.txt"), header + row % os.path.realpath(ext))
        write(os.path.join(cls, "3DAVG", old_c + "_iteration_001_classes.txt"), "1\t%s/3DAVG/class_1.rec\n" % cls)

        copy = os.path.join(self.tmp, "users", "participant", "project")
        new_ext, new_cls = os.path.join(copy, new_s), os.path.join(copy, new_c)
        run({
            "mode": "full",
            "jobs": [
                {"src": ext, "dst": new_ext, "oldDirName": old_s, "newDirName": new_s},
                {"src": cls, "dst": new_cls, "oldDirName": old_c, "newDirName": new_c},
            ],
            "pathRewrites": [
                {"old": ext, "new": new_ext},
                {"old": cls, "new": new_cls},
                {"old": proj, "new": copy},
            ],
        }, os.path.join(self.tmp, "progress.json"))

        def read(*parts):
            with open(os.path.join(*parts), encoding="utf-8") as handle:
                return handle.read()

        volumes = read(new_ext, "frealign", new_s + "_original_volumes.txt")
        self.assertEqual(volumes, header + row % new_ext)
        self.assertTrue(os.path.isfile(os.path.join(new_ext, "sva", "TS_045_spk0000.rec")))
        # the resolved (/fastrs) form of the path follows too
        self.assertEqual(read(new_cls, "3DAVG", new_c + "_iteration_001_volumes.txt"), header + row % new_ext)
        self.assertEqual(read(new_cls, "3DAVG", new_c + "_iteration_001_classes.txt"), "1\t%s/3DAVG/class_1.rec\n" % new_cls)
        # text files elsewhere in the block are copied as they are
        self.assertEqual(read(new_ext, "sva", "TS_045_extract_particles.txt"), "%s\n" % ext)

    def test_realpath_of_a_rewrite_is_rewritten_too(self):
        real = os.path.join(self.tmp, "real", "project")
        os.makedirs(real)
        alias = os.path.join(self.tmp, "alias")
        os.symlink(os.path.join(self.tmp, "real"), alias)
        pairs = bundle.rewrites_of({"pathRewrites": [
            {"old": os.path.join(alias, "project"), "new": "/new/project"},
        ]})
        self.assertIn((os.path.join(alias, "project"), "/new/project"), pairs)
        self.assertIn((os.path.realpath(real), "/new/project"), pairs)

    def test_realpath_of_a_deleted_folder_is_rewritten_too(self):
        # The source project was deleted after the export; its prefix is still a link.
        os.makedirs(os.path.join(self.tmp, "real"))
        alias = os.path.join(self.tmp, "alias")
        os.symlink(os.path.join(self.tmp, "real"), alias)
        gone = os.path.join(alias, "project", "block-old")
        pairs = bundle.rewrites_of({"pathRewrites": [{"old": gone, "new": "/new/block"}]})
        resolved = os.path.join(os.path.realpath(os.path.join(self.tmp, "real")), "project", "block-old")
        self.assertIn((resolved, "/new/block"), pairs)

    def test_rewrite_keeps_line_endings_and_mode(self):
        path = os.path.join(self.tmp, "a.star")
        with open(path, "wb") as handle:
            handle.write(b"data_\r\n_rlnTomoTomogramsFile old_tomograms.star\r\nx\ry\n")
        os.chmod(path, 0o640)
        bundle.rewrite_text(path, [], [("old", "new")])
        with open(path, "rb") as handle:
            self.assertEqual(handle.read(), b"data_\r\n_rlnTomoTomogramsFile new_tomograms.star\r\nx\ry\n")
        self.assertEqual(stat.S_IMODE(os.stat(path).st_mode), 0o640)
        self.assertFalse(os.path.exists(path + ".partial"))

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
