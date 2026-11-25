#!/bin/bash
# Not a library any more. nextPYP is installed and upgraded by the nextpyp program
# (lib/nextpyp-core); nothing in this release reads this file.
#
# It is here for one reader: the nextpyp command of a test build from before the installer
# was rebuilt. That command downloads the release it is upgrading to, loads this file from it,
# and calls np_activate. The function below stops it there, before it has stopped the
# website or moved a file, and says what to run instead.
np_activate() {
	echo "ERROR: This release cannot be installed by the nextpyp command of this install." >&2
	echo "       The installer was rebuilt, and this install is from a test build before that." >&2
	echo "       Download ./install of the new release into the install directory and run: ./install --replace" >&2
	echo "       Nothing was changed: the website is still running the installed version." >&2
	echo "       https://nextpyp.app/docs/start/upgrade.html" >&2
	exit 8
}
