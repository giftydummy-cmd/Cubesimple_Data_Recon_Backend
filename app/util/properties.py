"""Reader for Java ``.properties`` files.

The Spring Boot version of this backend was configured by ``application.properties``, and those
files are kept verbatim so nothing about deployment or documentation changes with the port to
Python. ``configparser`` cannot read them (it demands a ``[section]`` header), so the small subset
of the format the files actually use is parsed here:

* ``#`` and ``!`` line comments;
* ``key=value``, ``key:value`` and ``key value`` separators;
* a trailing backslash continuing a value onto the next line;
* the ``\\n \\t \\r \\\\ \\: \\= \\uXXXX`` escapes.
"""

from __future__ import annotations

from pathlib import Path
from typing import Dict

_SEPARATORS = "=:"
_ESCAPES = {"n": "\n", "t": "\t", "r": "\r", "f": "\f"}


def load_properties(path: Path) -> Dict[str, str]:
    """Reads a ``.properties`` file. Returns an empty dict when the file does not exist."""
    if not path.is_file():
        return {}
    return parse_properties(path.read_text(encoding="utf-8"))


def parse_properties(text: str) -> Dict[str, str]:
    """Parses ``.properties`` content. Later definitions of a key win, as in Java."""
    props: Dict[str, str] = {}
    for logical_line in _logical_lines(text):
        stripped = logical_line.lstrip()
        if not stripped or stripped[0] in "#!":
            continue
        key, value = _split(stripped)
        if key:
            props[key] = value
    return props


def _logical_lines(text: str):
    """Joins lines whose content ends in an odd number of backslashes."""
    buffer = ""
    for raw in text.splitlines():
        line = buffer + raw.lstrip() if buffer else raw
        if _ends_with_odd_backslash(line):
            buffer = line[:-1]
            continue
        buffer = ""
        yield line
    if buffer:
        yield buffer


def _ends_with_odd_backslash(line: str) -> bool:
    trailing = len(line) - len(line.rstrip("\\"))
    return trailing % 2 == 1


def _split(line: str) -> tuple[str, str]:
    """Finds the first unescaped separator and unescapes both halves."""
    index = 0
    while index < len(line):
        char = line[index]
        if char == "\\":
            index += 2
            continue
        if char in _SEPARATORS or char.isspace():
            break
        index += 1

    key = _unescape(line[:index]).strip()
    rest = line[index:]

    # A whitespace separator may be followed by an '=' or ':' that is the real separator.
    rest = rest.lstrip()
    if rest[:1] in tuple(_SEPARATORS):
        rest = rest[1:]

    return key, _unescape(rest.strip())


def _unescape(value: str) -> str:
    out: list[str] = []
    index = 0
    while index < len(value):
        char = value[index]
        if char != "\\" or index + 1 >= len(value):
            out.append(char)
            index += 1
            continue

        nxt = value[index + 1]
        if nxt == "u" and index + 5 < len(value) + 1:
            try:
                out.append(chr(int(value[index + 2: index + 6], 16)))
                index += 6
                continue
            except ValueError:
                pass  # not a valid escape; fall through and treat it literally
        out.append(_ESCAPES.get(nxt, nxt))
        index += 2
    return "".join(out)
