"""Shared helpers for disposable-emulator UI smoke tests."""
from pathlib import Path
import subprocess
import time
import xml.etree.ElementTree as ET


def dump_ui_nodes(adb_fn, remote_path, local_artifact=None, retries=3, shell_prefix=True):
    """Dump and parse a fresh Android UI hierarchy XML, rejecting stale or error dumps."""
    last_error = None
    for attempt in range(retries):
        try:
            if shell_prefix:
                adb_fn('shell', 'rm', '-f', remote_path)
                dump_out = adb_fn('shell', 'uiautomator', 'dump', remote_path)
                xml_text = adb_fn('shell', 'cat', remote_path)
            else:
                adb_fn('rm', '-f', remote_path)
                dump_out = adb_fn('uiautomator', 'dump', remote_path)
                xml_text = adb_fn('cat', remote_path)
            if 'ERROR:' in dump_out or 'dumped to:' not in dump_out:
                raise RuntimeError(f'uiautomator dump failed: {dump_out!r}')
            if not xml_text.strip():
                raise RuntimeError('uiautomator dump produced empty XML')
            nodes = list(ET.fromstring(xml_text).iter('node'))
            if local_artifact is not None:
                artifact_path = Path(local_artifact)
                artifact_path.parent.mkdir(parents=True, exist_ok=True)
                artifact_path.write_text(xml_text)
            return nodes
        except (subprocess.SubprocessError, ET.ParseError, RuntimeError) as error:
            last_error = error
            if attempt + 1 < retries:
                time.sleep(1)
    raise last_error
