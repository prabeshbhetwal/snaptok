"""Write the public source bundle without host account names, paths or extended attributes."""

import gzip
import os
from pathlib import Path
import sys
import tarfile
import tempfile


def write_source(bundle: Path, output: Path, timestamp: int):
    def clean(entry):
        base = Path(entry.name).name.lower()
        if (not (entry.isfile() or entry.isdir()) or base.startswith("._")
                or base in (".ds_store", "local.properties")
                or base.endswith((".keystore", ".jks", ".p12", ".p8"))):
            raise ValueError(f"Unexpected local entry in source bundle: {entry.name}")
        entry.uid = entry.gid = 0
        entry.uname = entry.gname = ""
        entry.mtime = timestamp
        entry.pax_headers.clear()
        return entry

    # A hard link publishes only a closed, complete archive and refuses a pre-existing destination.
    with tempfile.NamedTemporaryFile(dir=output.parent, prefix=".source-") as temp:
        with gzip.GzipFile(filename="", mode="wb", fileobj=temp, mtime=timestamp) as compressed:
            with tarfile.open(mode="w", fileobj=compressed) as archive:
                archive.add(bundle, arcname=bundle.name, filter=clean)
        temp.flush()
        os.link(temp.name, output)


if __name__ == "__main__":
    write_source(Path(sys.argv[1]), Path(sys.argv[2]), int(sys.argv[3]))
