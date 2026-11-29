"""Real yt-dlp downloader engine for LoopCast PC Processing Server."""

from __future__ import annotations

import asyncio
import json
import re
from pathlib import Path
from typing import Any

from .database import StudioDatabase
from .security import validate_download_url

PCT_RE = re.compile(r"\[download\]\s+([\d.]+)%")


class YtDlpPcEngine:
    def __init__(self, downloads_dir: Path, db: StudioDatabase):
        self.downloads_dir = downloads_dir
        self.downloads_dir.mkdir(parents=True, exist_ok=True)
        self.db = db
        self._active_procs: dict[str, asyncio.subprocess.Process] = {}

    async def probe_url(self, url: str) -> dict[str, Any]:
        if not validate_download_url(url):
            raise ValueError("Invalid or disallowed URL.")
        proc = await asyncio.create_subprocess_exec(
            "yt-dlp",
            "--dump-single-json",
            "--no-playlist",
            "--no-warnings",
            url,
            stdout=asyncio.subprocess.PIPE,
            stderr=asyncio.subprocess.PIPE,
        )
        stdout, stderr = await asyncio.wait_for(proc.communicate(), timeout=25.0)
        if proc.returncode != 0:
            raise RuntimeError(stderr.decode("utf-8", errors="replace").strip() or "yt-dlp probe failed")
        data = json.loads(stdout.decode("utf-8", errors="replace"))
        formats = []
        for f in (data.get("formats") or [])[-20:]:
            vcodec = f.get("vcodec") or "none"
            acodec = f.get("acodec") or "none"
            audio_only = vcodec == "none" and acodec != "none"
            formats.append(
                {
                    "format_id": str(f.get("format_id", "")),
                    "ext": str(f.get("ext", "mp4")),
                    "resolution": str(f.get("resolution") or ("audio" if audio_only else "unknown")),
                    "fps": f.get("fps"),
                    "vcodec": vcodec,
                    "acodec": acodec,
                    "filesize": f.get("filesize"),
                    "audio_only": audio_only,
                }
            )
        formats.reverse()
        return {
            "url": url,
            "title": str(data.get("title") or "Untitled Media"),
            "uploader": str(data.get("uploader") or "Unknown"),
            "duration": int(data.get("duration") or 0),
            "thumbnail": data.get("thumbnail"),
            "extractor": str(data.get("extractor") or "yt-dlp"),
            "formats": formats,
        }

    async def start_download(
        self,
        task_id: str,
        url: str,
        format_id: str,
        audio_only: bool,
        extract_mp3: bool,
        remux_mp4: bool,
    ) -> tuple[bool, str]:
        if not validate_download_url(url):
            return False, "Invalid or disallowed download URL."
        out_template = str(self.downloads_dir / "%(title)s.%(ext)s")
        argv = ["yt-dlp", "--newline", "--no-playlist", "--continue", "-o", out_template]
        if audio_only:
            argv += ["-f", format_id or "bestaudio/best"]
            if extract_mp3:
                argv += ["-x", "--audio-format", "mp3", "--audio-quality", "0"]
        else:
            argv += ["-f", format_id or "bestvideo+bestaudio/best"]
            if remux_mp4:
                argv += ["--merge-output-format", "mp4"]
        argv.append(url)

        try:
            proc = await asyncio.create_subprocess_exec(
                *argv, stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.PIPE
            )
        except FileNotFoundError:
            return False, "yt-dlp is not installed on PC PATH."
        except Exception as exc:
            return False, str(exc)

        self._active_procs[task_id] = proc
        self.db.upsert_task(task_id, "DOWNLOAD", "RUNNING", 0.0, f"Downloading {url}")
        self.db.add_log("PCDownloader", "INFO", f"Started yt-dlp download {task_id}")
        asyncio.create_task(self._monitor_download(task_id, proc, url))
        return True, f"Download started on PC ({task_id})."

    async def _monitor_download(self, task_id: str, proc: asyncio.subprocess.Process, url: str) -> None:
        assert proc.stdout is not None
        try:
            while True:
                line_bytes = await proc.stdout.readline()
                if not line_bytes:
                    break
                line = line_bytes.decode("utf-8", errors="replace").strip()
                m = PCT_RE.search(line)
                if m:
                    pct = max(0.0, min(1.0, float(m.group(1)) / 100.0))
                    self.db.upsert_task(task_id, "DOWNLOAD", "RUNNING", pct, f"Downloading {url} ({int(pct*100)}%)")
        finally:
            code = await proc.wait()
            self._active_procs.pop(task_id, None)
            if code == 0:
                self.db.upsert_task(task_id, "DOWNLOAD", "COMPLETED", 1.0, f"Downloaded {url}")
                self.db.add_log("PCDownloader", "INFO", f"Completed download {task_id}")
            else:
                stderr_text = ""
                if proc.stderr:
                    stderr_text = (await proc.stderr.read()).decode("utf-8", errors="replace").strip()[-300:]
                self.db.upsert_task(task_id, "DOWNLOAD", "FAILED", 0.0, f"Failed {url}", stderr_text or f"Exit {code}")

    async def cancel_download(self, task_id: str) -> bool:
        proc = self._active_procs.pop(task_id, None)
        if proc and proc.returncode is None:
            proc.terminate()
            self.db.upsert_task(task_id, "DOWNLOAD", "CANCELLED", 0.0, "Cancelled by user")
            return True
        return False

    async def update_ytdlp(self) -> tuple[bool, str]:
        try:
            proc = await asyncio.create_subprocess_exec(
                "yt-dlp", "-U", stdout=asyncio.subprocess.PIPE, stderr=asyncio.subprocess.PIPE
            )
            stdout, stderr = await asyncio.wait_for(proc.communicate(), timeout=60.0)
            out = (stdout + stderr).decode("utf-8", errors="replace").strip()
            return proc.returncode == 0, out[-240:] or "yt-dlp update completed."
        except Exception as exc:
            return False, str(exc)
