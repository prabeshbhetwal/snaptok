"""Keeps a download from an X post inside X.

When a post has no video, following its links can save an unrelated post instead of the photos.
Posts with their own photos stay on those photos. A link-only message may still name a video on X.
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
    if TwitterIE.suitable(result['url']) and '/photo/' in urllib.parse.urlsplit(result['url']).path:
        return True
    return not any(ie.suitable(result['url']) for ie in gen_extractor_classes()
                   if ie.IE_NAME.partition(':')[0] == 'twitter')


class _SnapTokTwitterIE(TwitterIE, plugin_name='snaptok'):
    def _extract_status(self, twid):
        status = super()._extract_status(twid)
        media = (status.get('extended_entities') or {}).get('media') if isinstance(status, dict) else None
        if (getattr(self, '_checking_video', False) and media
                and all(isinstance(item, dict) and item.get('type') == 'photo' for item in media)):
            raise ExtractorError('No video could be found in this tweet', expected=True)
        return status

    def _real_extract(self, url):
        self._checking_video = True
        try:
            return self._stay_on_x(super()._real_extract(url))
        finally:
            self._checking_video = False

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


def _public_album(status, post_id):
    """Only project the requested public status's own complete media list. Do not follow links or quotes."""
    user = status.get('user') or {}
    media = (status.get('extended_entities') or {}).get('media')
    if (str(status.get('id_str') or status.get('id')) != post_id or user.get('protected')
            or status.get('withheld_in_countries') or status.get('retweeted_status')
            or not isinstance(media, list) or not 1 <= len(media) <= 4):
        return None
    fields = ('type', 'expanded_url', 'media_url_https', 'ext_media_availability')
    images = []
    for item in media:
        if (not isinstance(item, dict) or item.get('type') != 'photo'
                or item.get('video_info') or item.get('audio_info') or item.get('ext_playlists')):
            return None
        images.append({key: item[key] for key in fields if key in item})
    return {'id': post_id, 'title': str(status.get('full_text') or status.get('text') or '')[:4000],
            'uploader': str(user.get('screen_name') or '')[:200], 'snaptok_photos': images, 'formats': []}


class SnapTokXPhotosIE(InfoExtractor):
    """Metadata-only fallback for the JavaScript-only public X page. Never selects or downloads video."""
    _VALID_URL = r'snaptokxphotos:(?P<id>[0-9]{6,25})$'

    def _real_extract(self, url):
        post_id = self._match_id(url)
        twitter = self._downloader.get_info_extractor('Twitter')
        status = twitter._extract_status(post_id)
        album = _public_album(status, post_id) if isinstance(status, dict) else None
        if not album:
            raise ExtractorError('No complete public X photo album', expected=True)
        return album


class SnapTokCheckXIE(InfoExtractor):
    """A made-up link that SnapTok uses to test an engine before installing it. It needs no network."""
    _VALID_URL = r'snaptokcheck:(?P<id>link)'

    def _real_extract(self, url):
        twitter = self._downloader.get_info_extractor('Twitter')
        inside = twitter.url_result('https://x.com/i/broadcasts/1')
        kind = 'inside' if twitter._stay_on_x(inside) is inside else 'nothing'
        if not callable(getattr(twitter, '_extract_status', None)):
            kind = 'incompatible'
        for outside in ('https://media.invalid/video', 'https://x.com/snaptok', 'https://x.com/other/status/123456789/photo/1'):
            try:
                twitter._stay_on_x(twitter.url_result(outside))
            except ExtractorError:
                continue
            kind = 'outside'
        return {'id': self._match_id(url), 'title': 'Link check', 'snaptok_kind': kind,
                'formats': [{'url': 'https://media.invalid/360.mp4', 'width': 640, 'height': 360}]}
