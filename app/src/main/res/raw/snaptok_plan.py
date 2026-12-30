"""Prepares each item before yt-dlp picks its formats.

It puts formats that the source marked down behind all others, whatever their resolution. It leaves only the formats
that suit the chosen container, because a format selector cannot match the sound to the video it picked. It also keeps
all items of one post within a single size limit, and names the staged files of an item after its id.
"""
import hashlib
import re
from pathlib import Path

from yt_dlp.postprocessor.common import PostProcessor

STAGED_ITEM = re.compile(r'video-[0-9]{3,}(=[^.]+)?\.(mp4|webm|mkv|.+\.(srt|vtt))')
WEB_CODECS = ('vp8', 'vp9', 'vp08', 'vp09', 'opus', 'vorbis')
# What the bundled FFmpeg copies into an MP4, by the names that sources use.
MP4_CODECS = {
    'vcodec': ('avc', 'h264', 'h.264', 'x264', 'hev', 'hvc', 'h265', 'h.265', 'dvh', 'av01', 'av1', 'vp9', 'vp09', 'mp4v'),
    'acodec': ('mp4a', 'aac', 'mp3', 'opus', 'vorbis', 'ac-3', 'ac3', 'ec-3', 'eac3', 'dts', 'flac', 'alac'),
}
# It refuses these even when the source has them in an MP4 already.
NEVER_MP4 = ('vp8', 'vp08', 'ac-4', 'ac4', 'speex')


def _known(codec):
    return codec if codec and codec != 'none' else ''


def _standing(fmt):
    """Below -1, yt-dlp's default, a format is damaged, watermarked or a preview. Higher values are only a taste."""
    preference = fmt.get('preference')
    return min(-1, preference) if isinstance(preference, (int, float)) else -1


def _resolution(fmt):
    """The shorter edge, which yt-dlp compares too, or 0 when it is unknown."""
    edges = [edge for edge in (fmt.get('width'), fmt.get('height')) if edge]
    return min(edges, default=0)


def _is_web(fmt, key):
    """VP8, VP9, Opus and Vorbis belong in WebM. AV1 fits both, so it goes by the source file."""
    codec = _known(fmt.get(key)).lower()
    if key == 'vcodec' and codec.startswith(('av01', 'av1')):
        return False
    return codec.startswith(WEB_CODECS) or fmt.get('ext') in ('webm', 'weba', 'opus', 'ogg')


def _can_be_mp4(fmt):
    def fits(key):
        codec = _known(fmt.get(key)).lower()
        if not codec:
            # Video of an unknown codec in a WebM may be VP8.
            return key == 'acodec' or fmt.get(key) == 'none' or fmt.get('ext') != 'webm'
        return codec.startswith(MP4_CODECS[key]) or (
            fmt.get('ext') in ('mp4', 'm4v', 'm4a') and not codec.startswith(NEVER_MP4))
    return fits('vcodec') and fits('acodec')


def _has_sound(formats):
    return any(f.get('acodec') != 'none' for f in formats)


def _staged_id(item_id):
    """The id as a part of a file name. A hash keeps ids apart that differ only in what is left out."""
    name = re.sub(r'[^A-Za-z0-9_-]', '_', item_id)[:64]
    if name == item_id:
        return name
    return f'{name}={hashlib.sha256(item_id.encode("utf-8", "surrogatepass")).hexdigest()[:8]}'


class SnapTokPlanPP(PostProcessor):
    def __init__(self, downloader=None, container='auto', height=0):
        super().__init__(downloader)
        self._container = container
        self._max_height = int(height)
        self._size_limit = None

    def run(self, info):
        if info.get('playlist_index') is not None:
            # Another item can move to this position between two attempts. It must not resume the files of this one.
            info['snaptok_item'] = '=' + _staged_id(str(info.get('id')))
        if self._container == 'audio':
            return [], info
        self._share_size_limit()
        if info.get('formats'):
            # Some direct WebM hosts send audio/webm even for VP9 video. Treat the
            # unprobed stream as unknown. Android still verifies the actual video track.
            if info.get('direct') and info.get('extractor_key') == 'Generic' and len(info['formats']) == 1:
                stream = info['formats'][0]
                if stream.get('ext') == 'webm' and stream.get('vcodec') == 'none' and not stream.get('acodec'):
                    stream.pop('vcodec')
            # The sort is stable, so formats of equal standing keep the order that yt-dlp gave them.
            info['formats'] = sorted(info['formats'], key=_standing)
        if self._container != 'mkv':
            self._fit_container(info)
        return [], info

    def _share_size_limit(self):
        params = self._downloader.params
        self._size_limit = self._size_limit or params.get('max_filesize')
        if self._size_limit:
            folder = Path(params['outtmpl']['default']).parent
            staged = [f for f in folder.glob('video-*') if STAGED_ITEM.fullmatch(f.name)]
            # yt-dlp reads zero as "no limit".
            params['max_filesize'] = max(1, self._size_limit - sum(f.stat().st_size for f in staged))

    def _fit_container(self, info):
        # yt-dlp has sorted these already, worst first.
        formats = list(info.get('formats') or [])
        videos = [f for f in formats if f.get('vcodec') != 'none']
        sounds = [f for f in formats if f.get('vcodec') == 'none' and f.get('acodec') != 'none']
        if not videos:
            return

        if self._container == 'mp4':
            possible, possible_sounds = [f for f in videos if _can_be_mp4(f)], [f for f in sounds if _can_be_mp4(f)]
            # Failing is more honest than leaving out the sound that the post has.
            if possible and (_has_sound(possible + possible_sounds) or not _has_sound(videos + sounds)):
                videos, sounds = possible, possible_sounds
            # A damaged or watermarked MP4 is no replacement for a good video either.
            fitting = [f for f in videos if not _is_web(f, 'vcodec') and _standing(f) == _standing(videos[-1])]
            if self._max_height and _resolution(videos[-1]):
                # The container must not lead above the user's limit, or further above it than necessary.
                limit = max(self._max_height, _resolution(videos[-1]))
                fitting = [f for f in fitting if _resolution(f) <= limit]
            # A silent MP4 is no replacement for a video that has sound.
            if fitting and (sounds or _has_sound(fitting)):
                videos = fitting

        best = videos[-1]
        web = self._container != 'mp4' and (_is_web(best, 'vcodec') or best.get('ext') == 'webm')
        language = max((f.get('language_preference') or -1 for f in sounds), default=-1)
        matching = [f for f in sounds if _is_web(f, 'acodec') == web and (f.get('language_preference') or -1) == language]
        keep = {id(f) for f in videos + (matching or sounds)}
        info['formats'] = [f for f in formats if id(f) in keep]
