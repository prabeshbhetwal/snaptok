"""Keeps a download from an X post inside X.

When a post has no video, yt-dlp follows the first link in it, or the link of its preview card. For a photo post that
saved whatever video the link led to. Here only a link to a video or another post on X is followed. A post with any other
link counts as one without a video, so SnapTok looks for its photos.
"""
import urllib.parse

from yt_dlp.extractor import gen_extractor_classes
from yt_dlp.extractor.common import InfoExtractor
from yt_dlp.extractor.twitter import TwitterIE
from yt_dlp.utils import ExtractorError, determine_ext

# X also serves older videos from twimg.com.
X_DOMAINS = ('x.com', 'twitter.com', 'twimg.com', 'twitter3e4tixl4xyajtrzo62zg5vztmjuricljdp2c5kshju4avyoid.onion')


def _leaves_x(result):
    """True for a result that sends yt-dlp on to another site. A video that X itself returned is no such result."""
    if result.get('_type') not in ('url', 'url_transparent'):
        return False
    try:
        host = urllib.parse.urlsplit(result.get('url') or '').hostname or ''
    except ValueError:
        return True
    if not any(host == domain or host.endswith(f'.{domain}') for domain in X_DOMAINS):
        return True
    if host.endswith('.twimg.com') and determine_ext(result['url'], None) in ('mp4', 'm3u8', 'webm'):
        return False
    # yt-dlp reads any other page of X, such as a profile, with its generic extractor. That can end on another site.
    return not any(ie.suitable(result['url']) for ie in gen_extractor_classes()
                   if ie.IE_NAME.partition(':')[0] == 'twitter')


class _SnapTokTwitterIE(TwitterIE, plugin_name='snaptok'):
    def _real_extract(self, url):
        return self._stay_on_x(super()._real_extract(url))

    def _stay_on_x(self, result):
        if result.get('_type') == 'playlist':
            entries = list(result['entries'])
            kept = [entry for entry in entries if not _leaves_x(entry)]
            if kept or not entries:
                return {**result, 'entries': kept}
        elif not _leaves_x(result):
            return result
        # SnapTok looks for exactly this sentence, which is yt-dlp's own, and then tries the photos of the post.
        raise ExtractorError('No video could be found in this tweet', expected=True)


# Keep the name that SnapTok reads in error messages.
_SnapTokTwitterIE.IE_NAME = TwitterIE.IE_NAME.partition('+')[0]


class SnapTokCheckXIE(InfoExtractor):
    """A made-up link that SnapTok uses to test an engine before installing it. It needs no network."""
    _VALID_URL = r'snaptokcheck:(?P<id>link)'

    def _real_extract(self, url):
        twitter = self._downloader.get_info_extractor('Twitter')
        inside = twitter.url_result('https://x.com/i/broadcasts/1')
        kind = 'inside' if twitter._stay_on_x(inside) is inside else 'nothing'
        for outside in ('https://media.invalid/video', 'https://x.com/snaptok'):
            try:
                twitter._stay_on_x(twitter.url_result(outside))
            except ExtractorError:
                continue
            kind = 'outside'
        return {'id': self._match_id(url), 'title': 'Link check', 'snaptok_kind': kind,
                'formats': [{'url': 'https://media.invalid/360.mp4', 'width': 640, 'height': 360}]}
