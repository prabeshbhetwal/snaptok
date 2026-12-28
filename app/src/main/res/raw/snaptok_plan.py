"""Prepares each item before yt-dlp picks its formats.

It puts formats that the source marked down behind all others, whatever their resolution. It leaves only the formats
that suit the chosen container, because a format selector cannot match the sound to the video it picked. It also keeps
all items of one post within a single size limit, and names the staged files of an item after its id.
"""
import re
from pathlib import Path

from yt_dlp.postprocessor.common import PostProcessor

STAGED_ITEM = re.compile(r'video-[0-9]{3,}(=[^.]+)?\.(mp4|webm|mkv|.+\.(srt|vtt))')
WEB_CODECS = ('vp8', 'vp9', 'vp08', 'vp09', 'opus', 'vorbis')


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


class SnapTokPlanPP(PostProcessor):
    def __init__(self, downloader=None, container='auto', height=0):
        super().__init__(downloader)
        self._container = container
        self._max_height = int(height)
        self._size_limit = None

    def run(self, info):
        if info.get('playlist_index') is not None:
            # Another item can move to this position between two attempts. It must not resume the files of this one.
            info['snaptok_item'] = '=' + re.sub(r'[^A-Za-z0-9_-]', '_', str(info.get('id')))[:64]
        if self._container == 'audio':
            return [], info
        self._share_size_limit()
        if info.get('formats'):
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
            # A damaged or watermarked MP4 is no replacement for a good video either.
            fitting = [f for f in videos if not _is_web(f, 'vcodec') and _standing(f) == _standing(videos[-1])]
            if 0 < _resolution(videos[-1]) <= self._max_height:
                # The user's limit can be met, so the container must not lead above it.
                fitting = [f for f in fitting if _resolution(f) <= self._max_height]
            # A silent MP4 is no replacement for a video that has sound.
            if fitting and (sounds or any(f.get('acodec') != 'none' for f in fitting)):
                videos = fitting

        best = videos[-1]
        web = self._container != 'mp4' and (_is_web(best, 'vcodec') or best.get('ext') == 'webm')
        language = max((f.get('language_preference') or -1 for f in sounds), default=-1)
        matching = [f for f in sounds if _is_web(f, 'acodec') == web and (f.get('language_preference') or -1) == language]
        keep = {id(f) for f in videos + (matching or sounds)}
        info['formats'] = [f for f in formats if id(f) in keep]
