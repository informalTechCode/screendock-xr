# SPDX-License-Identifier: MIT
"""Archive the exact checkout and verified published runtime source material."""

import argparse
from concurrent.futures import ThreadPoolExecutor
import gzip
import hashlib
from io import BytesIO
from pathlib import Path
import tarfile
from tempfile import TemporaryDirectory
from urllib.error import URLError
from urllib.parse import urlsplit
from urllib.request import urlopen

from verify_repository import ROOT, SOURCE_DIR, inventory, project_archive, published_source_path, release_commit, require


SOURCE_BYTES_MAX = 8 * 1024 * 1024
SOURCE_HOSTS = {"dl.google.com", "repo.maven.apache.org"}


def published_source(entry):
    coordinate = entry["coordinate"]
    url = entry["source_archive"]
    require(urlsplit(url).hostname in SOURCE_HOSTS, f"Unexpected source host for {coordinate}")
    for attempt in range(3):
        try:
            with urlopen(url, timeout=30) as response:
                require(urlsplit(response.geturl()).hostname in SOURCE_HOSTS, f"Unexpected redirect for {coordinate}")
                data = response.read(SOURCE_BYTES_MAX + 1)
            break
        except (URLError, TimeoutError):
            if attempt == 2:
                raise
    require(len(data) <= SOURCE_BYTES_MAX, f"Oversized published source for {coordinate}")
    require(hashlib.sha256(data).hexdigest() == entry["source_sha256"],
            f"Published source SHA-256 changed for {coordinate}")
    return published_source_path(entry), data


def write_bundle(destination, commit, git_archive, sources):
    with (tarfile.open(fileobj=BytesIO(git_archive), mode="r:") as project,
          destination.open("wb") as bundle,
          gzip.GzipFile(filename="", fileobj=bundle, mode="wb", mtime=0) as compressed,
          tarfile.open(fileobj=compressed, mode="w|", pax_headers={"comment": commit}) as output,
          ThreadPoolExecutor(max_workers=8) as downloads):
        for member in project:
            require(not member.name.startswith(SOURCE_DIR + "/"), "Source bundle namespace already exists")
            content = project.extractfile(member) if member.isfile() else None
            output.addfile(member, content)
        for name, data in downloads.map(published_source, sources):
            member = tarfile.TarInfo(name)
            member.size = len(data)
            output.addfile(member, BytesIO(data))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    args = parser.parse_args()
    commit = release_commit(ROOT)
    git_archive = project_archive(ROOT, commit)
    sources = inventory()["jvm"]
    with TemporaryDirectory(dir=args.output.parent) as directory:
        staged = Path(directory) / "source.tar.gz"
        write_bundle(staged, commit, git_archive, sources)
        staged.replace(args.output)


if __name__ == "__main__":
    try:
        main()
    except ValueError as failure:
        raise SystemExit(str(failure)) from failure
