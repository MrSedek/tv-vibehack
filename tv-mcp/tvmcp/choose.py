"""Pick the title the owner meant from Lampa's TMDB search results."""

import re

_PUNCT = re.compile(r"[^\w\s]|_")
_SPACES = re.compile(r"\s+")


def normalize(text: object) -> str:
    """Lower case, `ё` as `е`, punctuation gone, runs of spaces collapsed."""
    text = str(text or "").lower().replace("ё", "е")
    return _SPACES.sub(" ", _PUNCT.sub(" ", text)).strip()


def choose(
    items: list[dict], query: str, year: int | None = None, kind: str | None = None
) -> tuple[dict | None, list[dict]]:
    """The one item whose title or original title is the query (after `year` and `kind` filters), or
    None with the items worth offering to the owner."""
    candidates = [
        i for i in items
        if (year is None or str(i.get("year")) == str(year)) and (kind is None or i.get("type") == kind)
    ]
    wanted = normalize(query)
    exact = [
        i for i in candidates
        if wanted and wanted in (normalize(i.get("title")), normalize(i.get("original_title")))
    ]
    if len(exact) == 1:
        return exact[0], exact
    if exact:
        return None, exact
    return None, candidates or list(items)
