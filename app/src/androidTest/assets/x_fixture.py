"""Answers the X extractor from status.json beside this file, so its tests need no network."""
import json
from pathlib import Path

from yt_dlp.extractor.generic import GenericIE
from yt_dlp.extractor.twitter import TwitterBroadcastIE, TwitterIE

FIXTURE = Path(__file__).with_name('status.json')


def _broadcast(self, url):
    return {'id': self._match_id(url), 'title': 'Broadcast', 'formats': [{'url': 'https://media.invalid/live.mp4'}]}


def _generic(self, url):
    """Stands in for any page or file. A page may redirect to a video on another site."""
    return {'id': 'file' if url.endswith('.mp4') else 'redirected', 'title': 'Generic', 'formats': [{'url': 'https://media.invalid/other.mp4'}]}


# Keep the installed plugin's status handling intact. Stub only the network responses.
TwitterIE._call_graphql_api = lambda self, endpoint, twid, *args, **kwargs: json.loads(FIXTURE.read_text())[twid]
TwitterIE._graphql_to_legacy = lambda self, response, twid: response
TwitterIE._call_api = lambda self, endpoint, twid, *args, **kwargs: json.loads(FIXTURE.read_text())[twid]
TwitterIE._call_syndication_api = lambda self, twid: json.loads(FIXTURE.read_text())[twid]
TwitterBroadcastIE._real_extract = _broadcast
GenericIE._real_extract = _generic
