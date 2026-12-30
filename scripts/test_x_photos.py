"""Offline public-metadata tests using the exact extractor that is packaged for Android."""

from pathlib import Path
import runpy
import sys
import unittest
from types import SimpleNamespace


RAW = Path(__file__).resolve().parents[1] / "app/src/main/res/raw"


class PhotoFallbackTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        sys.path.insert(0, str(RAW / "ytdlp"))
        try:
            cls.plugin = runpy.run_path(str(RAW / "snaptok_x.py"))
        finally:
            sys.path.pop(0)

    def setUp(self):
        self.post_id = "123456789012345"
        self.status = {
            "id_str": self.post_id, "user": {"screen_name": "fixture"}, "full_text": "Album",
            "extended_entities": {"media": [
                {"type": "photo", "expanded_url": f"https://x.com/fixture/status/{self.post_id}/photo/{i}",
                 "media_url_https": f"https://pbs.twimg.com/media/photo{i}.jpg", "extra": "omitted"}
                for i in (1, 2)
            ]},
        }

    def test_reads_only_the_requested_posts_ordered_public_photos(self):
        calls = []
        def status(post):
            calls.append(post)
            return self.status
        extractor = self.plugin["SnapTokXPhotosIE"]()
        extractor.set_downloader(SimpleNamespace(get_info_extractor=lambda name: SimpleNamespace(_extract_status=status)))
        result = extractor._real_extract(f"snaptokxphotos:{self.post_id}")
        self.assertEqual(calls, [self.post_id])
        self.assertEqual(result["formats"], [])
        self.assertEqual([item["media_url_https"] for item in result["snaptok_photos"]],
                         ["https://pbs.twimg.com/media/photo1.jpg", "https://pbs.twimg.com/media/photo2.jpg"])
        self.assertNotIn("extra", result["snaptok_photos"][0])

    def test_never_follows_related_posts_or_treats_a_preview_as_a_complete_album(self):
        album = self.plugin["_public_album"]
        self.assertIsNone(album(self.status, "777777777"))
        for extra in ({"retweeted_status": self.status}, {"user": {"protected": True}},
                      {"extended_entities": {}}, {"withheld_in_countries": ["AU"]}):
            self.assertIsNone(album({**self.status, **extra}, self.post_id))
        self.status["extended_entities"]["media"][1]["type"] = "video"
        self.assertIsNone(album(self.status, self.post_id))
        self.assertTrue(self.plugin["_leaves_x"]({"_type": "url", "url": "https://x.com/other/status/123456789/photo/1"}))
        self.assertFalse(self.plugin["_leaves_x"]({"_type": "url", "url": "https://x.com/other/status/123456789"}))


if __name__ == "__main__":
    unittest.main()
