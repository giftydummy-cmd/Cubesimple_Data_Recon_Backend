"""Launcher: reads the same ``application.properties`` the app does, then starts uvicorn on the
configured host and port.

    python run.py
    python run.py --server.port=9000 --bigquery.table=some_other_table
    python run.py --reload                 # auto-restart on source changes

Any ``--key=value`` argument is treated as a configuration override, exactly as ``-Dkey=value`` was
under Maven.

The dependencies live in the project's ``.venv``, so starting this with a different interpreter
would fail on the first import. Rather than making that everyone's problem, the script hands itself
over to ``.venv`` when it finds one — so plain ``python run.py`` works from any terminal.
"""

from __future__ import annotations

import os
import subprocess
import sys
from pathlib import Path

PROJECT_ROOT = Path(__file__).resolve().parent

#: Set on the child so a re-exec can never loop, however the paths compare.
_REEXEC_FLAG = "DATA_RECON_VENV_REEXEC"

_INSTALL_HINT = f"""
Dependencies are not installed for this interpreter:

    {sys.executable}

Create the project virtual environment and install them:

    cd "{PROJECT_ROOT}"
    python -m venv .venv
    {'.venv\\Scripts\\pip' if os.name == 'nt' else '.venv/bin/pip'} install -r requirements.txt

Then run this script again.
"""


def _venv_python() -> Path | None:
    """The project venv's interpreter, or None when there is no venv to hand over to."""
    relative = "Scripts/python.exe" if os.name == "nt" else "bin/python"
    candidate = PROJECT_ROOT / ".venv" / relative
    return candidate if candidate.is_file() else None


def _reexec_in_venv() -> None:
    """Restarts this script under ``.venv`` unless that is already the running interpreter."""
    if os.environ.get(_REEXEC_FLAG):
        return
    target = _venv_python()
    if target is None:
        return
    try:
        if Path(sys.executable).resolve() == target.resolve():
            return
    except OSError:
        return

    # flush: the child writes to the same console, and an unflushed parent line would surface
    # after the server's own output instead of before it.
    print(f"Using the project virtual environment at {target}", flush=True)
    # subprocess rather than os.execv: on Windows execv flattens argv into a command line without
    # quoting, so a project path containing a space -- "AI DataRecon" -- is split into two
    # arguments and the interpreter is never found.
    command = [str(target), str(Path(__file__).resolve()), *sys.argv[1:]]
    try:
        completed = subprocess.run(command, env={**os.environ, _REEXEC_FLAG: "1"})
    except KeyboardInterrupt:
        raise SystemExit(130) from None
    raise SystemExit(completed.returncode)


_reexec_in_venv()

try:
    import uvicorn

    from app.config.app_config import AppConfig
    from app.exception.errors import ConfigurationException
    from app.logging_config import configure
except ModuleNotFoundError as e:
    print(f"\n{e.__class__.__name__}: {e}", file=sys.stderr)
    print(_INSTALL_HINT, file=sys.stderr)
    raise SystemExit(1) from None


def main() -> int:
    argv = sys.argv[1:]
    reload_enabled = "--reload" in argv
    overrides = AppConfig.parse_cli_overrides([a for a in argv if a != "--reload"])

    configure(level=overrides.get("logging.level", "INFO").upper())

    try:
        config = AppConfig.load(overrides)
    except ConfigurationException as e:
        print(f"\nConfiguration error: {e}\n", file=sys.stderr)
        return 1

    uvicorn.run(
        "app.main:app",
        host=config.server_host,
        port=config.server_port,
        reload=reload_enabled,
        log_config=None,       # logging is already configured above
        access_log=False,      # our own middleware writes the access log
        timeout_graceful_shutdown=config.server_stop_delay_seconds,
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
