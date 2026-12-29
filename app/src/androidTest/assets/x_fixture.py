"""Answers the X extractor from status.json beside this file, so its tests need no network."""
import json
from pathlib import Path

from yt_dlp.extractor.twitter import TwitterBroadcastIE, TwitterIE

FIXTURE = Path(__file__).with_name('status.json')


def _broadcast(self, url):
    return {'id': self._match_id(url), 'title': 'Broadcast', 'formats': [{'url': 'https://media.invalid/live.mp4'}]}


TwitterIE._extract_status = lambda self, twid: json.loads(FIXTURE.read_text())[twid]
TwitterBroadcastIE._real_extract = _broadcast
