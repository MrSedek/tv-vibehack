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
    """The one item the owner meant (after `year` and `kind` filters), or None with the items worth offering.

    In order: the single exact title or original title match; the single remaining candidate; the single
    candidate whose title contains the query or is contained in it; otherwise nothing is picked."""
    candidates = [
        i for i in items
        if (year is None or str(i.get("year")) == str(year)) and (kind is None or i.get("type") == kind)
    ]
    wanted = normalize(query)

    def names(i: dict) -> list[str]:
        return [n for n in (normalize(i.get("title")), normalize(i.get("original_title"))) if n]

    exact = [i for i in candidates if wanted and wanted in names(i)]
    if len(exact) == 1:
        return exact[0], exact
    if exact:
        return None, exact
    if len(candidates) == 1:
        return candidates[0], candidates
    partial = [i for i in candidates if wanted and any(wanted in n or n in wanted for n in names(i))]
    if len(partial) == 1:
        return partial[0], partial
    return None, partial or candidates or list(items)
