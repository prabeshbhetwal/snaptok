"""Records what Instagram said about each item of a post.

yt-dlp drops the items it cannot read and gives a photo and a withheld video the same empty format list, so
SnapTok could not tell a complete post from an incomplete one. Every source item keeps its own position here.
"""
import re

from yt_dlp.extractor.common import InfoExtractor
from yt_dlp.extractor.instagram import InstagramIE
from yt_dlp.utils import ExtractorError

KINDS = {1: 'photo', 2: 'video'}
# Far above what Instagram allows. A larger number is not believed.
MAX_ITEMS = 50


def _declared_count(value):
    """The number of items that Instagram states, or None. It may arrive as text."""
    if isinstance(value, str) and re.fullmatch(r'[0-9]{1,3}', value):
        value = int(value)
    return value if type(value) is int and 0 < value <= MAX_ITEMS else None


class _SnapTokInstagramIE(InstagramIE, plugin_name='snaptok'):
    def _extract_product(self, product_info, *args, **kwargs):
        result = super()._extract_product(product_info, *args, **kwargs)
        product = product_info[0] if isinstance(product_info, list) else product_info
        children = product.get('carousel_media') or []
        declared = _declared_count(product.get('carousel_media_count'))

        if result.get('_type') != 'playlist':
            if children or product.get('media_type') == 8 or (declared or 0) > 1:
                # SnapTok looks for this sentence and then tries the public photo embed, which must not show fewer items.
                total = max(declared or 0, len(children))
                raise ExtractorError('Instagram did not return the items of this post' + (f' ({total} expected)' if total else ''),
                                     expected=True)
            return result

        readable = iter(result['entries'])
        shared = {key: value for key, value in result.items() if key not in ('_type', 'entries')}
        entries = []
        for index in range(max(len(children), declared or 0)):
            child = children[index] if index < len(children) else None
            if isinstance(child, dict):
                entry = next(readable)
                entry['snaptok_kind'] = KINDS.get(child.get('media_type'), 'unknown')
            else:
                entry = {**shared, 'id': f'{shared["id"]}_{index + 1}', 'formats': [], 'snaptok_kind': 'unavailable'}
            # The number of returned items proves nothing about the total, so it is never recorded as one.
            if declared and declared >= len(children):
                entry['snaptok_count'] = declared
            entries.append(entry)
        return {**result, 'entries': entries}


# Keep the name that SnapTok reads in error messages.
_SnapTokInstagramIE.IE_NAME = InstagramIE.IE_NAME.partition('+')[0]


class SnapTokCheckIE(InfoExtractor):
    """A made-up post that SnapTok uses to test an engine before installing it. It needs no network."""
    _VALID_URL = r'snaptokcheck:(?P<id>post)'

    def _real_extract(self, url):
        video = {'pk': '3', 'media_type': 2, 'video_versions': [
            {'id': str(height), 'url': f'https://media.invalid/{height}.mp4', 'width': height * 16 // 9, 'height': height}
            for height in (1080, 720)]}
        post = self._downloader.get_info_extractor('Instagram')._extract_product({
            'pk': '9', 'media_type': 8, 'carousel_media_count': '3',
            'carousel_media': [{'pk': '1', 'media_type': 1}, None, video],
        }, video_id=self._match_id(url), get_comments=False)
        for entry in post['entries']:
            for fmt in entry['formats']:
                fmt['preference'] = 10 if fmt['height'] == 720 else None
        return post
