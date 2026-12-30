from pathlib import Path
import tarfile
import tempfile
import unittest

from write_android_source import write_source


class SourceBundleTest(unittest.TestCase):
    def test_archive_is_repeatable_and_has_no_host_metadata(self):
        with tempfile.TemporaryDirectory() as temp:
            bundle = Path(temp, "source")
            bundle.mkdir()
            (bundle / "README").write_text("test")
            first, second = Path(temp, "first.tar.gz"), Path(temp, "second.tar.gz")
            write_source(bundle, first, 123)
            write_source(bundle, second, 123)
            self.assertEqual(first.read_bytes(), second.read_bytes())
            with tarfile.open(first) as source:
                self.assertEqual(source.getnames(), ["source", "source/README"])
                for entry in source:
                    self.assertEqual((entry.uid, entry.gid, entry.uname, entry.gname), (0, 0, "", ""))
                    self.assertFalse(entry.pax_headers)
            with self.assertRaises(FileExistsError):
                write_source(bundle, first, 456)
            self.assertEqual(first.read_bytes(), second.read_bytes())

    def test_rejected_input_never_leaves_a_release_file(self):
        for name in ("._README", ".DS_Store", "local.properties", "release.jks", "signing.p12"):
            with self.subTest(name=name), tempfile.TemporaryDirectory() as temp:
                bundle = Path(temp, "source")
                bundle.mkdir()
                (bundle / name).touch()
                output = Path(temp, "source.tar.gz")
                with self.assertRaises(ValueError):
                    write_source(bundle, output, 123)
                self.assertFalse(output.exists())
