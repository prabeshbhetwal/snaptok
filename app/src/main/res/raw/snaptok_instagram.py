"""Records what Instagram said about each item of a post.

yt-dlp drops the items it cannot read and gives a photo and a withheld video the same empty format list, so
SnapTok could not tell a complete post from an incomplete one. Every source item keeps its own position here.
"""
from yt_dlp.extractor.instagram import InstagramIE
from yt_dlp.utils import ExtractorError

KINDS = {1: 'photo', 2: 'video'}


class _SnapTokInstagramIE(InstagramIE, plugin_name='snaptok'):
    def _extract_product(self, product_info, *args, **kwargs):
        result = super()._extract_product(product_info, *args, **kwargs)
        product = product_info[0] if isinstance(product_info, list) else product_info
        children = product.get('carousel_media') or []
        declared = product.get('carousel_media_count')
        count = max(len(children), declared if isinstance(declared, int) else 0)

        if result.get('_type') != 'playlist':
            if count or product.get('media_type') == 8:
                raise ExtractorError('Instagram did not return the items of this post', expected=True)
            return result

        readable = iter(result['entries'])
        shared = {key: value for key, value in result.items() if key not in ('_type', 'entries')}
        entries = []
        for index in range(count):
            child = children[index] if index < len(children) else None
            if isinstance(child, dict):
                entry = next(readable)
                entry['snaptok_kind'] = KINDS.get(child.get('media_type'), 'unknown')
            else:
                entry = {**shared, 'id': f'{shared["id"]}_{index + 1}', 'formats': [], 'snaptok_kind': 'unavailable'}
            entry['snaptok_count'] = count
            entries.append(entry)
        return {**result, 'entries': entries}


# Keep the name that SnapTok reads in error messages.
_SnapTokInstagramIE.IE_NAME = InstagramIE.IE_NAME.partition('+')[0]
