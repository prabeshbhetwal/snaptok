"""Feeds synthetic post data through the Instagram extractor that SnapTok installs. The files come from the test folder."""
import json
from pathlib import Path

from yt_dlp.extractor.common import InfoExtractor


class SnapTokFixtureIE(InfoExtractor):
    _VALID_URL = r'snaptokfixture:(?P<id>.+)'

    def _real_extract(self, url):
        source = Path(self._match_id(url))
        instagram = self._downloader.get_info_extractor('Instagram')
        post = instagram._extract_product(json.loads(source.read_text()), video_id='Fixture', get_comments=False)
        for entry in post['entries']:
            for fmt in entry['formats']:
                fmt['url'] = fmt['url'].replace('https://media.invalid', source.parent.as_uri())
        return post
