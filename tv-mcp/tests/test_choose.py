from tvmcp.choose import choose

DUNE_84 = {"id": 841, "type": "movie", "title": "Дюна", "original_title": "Dune", "year": "1984"}
DUNE_21 = {"id": 438631, "type": "movie", "title": "Дюна", "original_title": "Dune", "year": "2021"}
DUNE_PART2 = {"id": 693134, "type": "movie", "title": "Дюна: Часть вторая", "original_title": "Dune: Part Two", "year": "2024"}


def test_choose_exact_title():
    picked, options = choose([DUNE_PART2, DUNE_21], "дюна", None)
    assert picked is DUNE_21 and options == [DUNE_21]


def test_choose_original_title():
    picked, _ = choose([DUNE_PART2, DUNE_21], "Dune: Part Two")
    assert picked is DUNE_PART2


def test_choose_normalizes_case_yo_punctuation():
    yolki = {"id": 1, "type": "movie", "title": "Ёлки", "original_title": "Yolki", "year": "2010"}
    assert choose([yolki], "ёлки")[0] is yolki
    assert choose([yolki], "ЕЛКИ")[0] is yolki
    t2 = {"id": 2, "type": "movie", "title": "Терминатор 2: Судный день", "original_title": "T2", "year": "1991"}
    assert choose([t2], "терминатор 2 судный день")[0] is t2
    assert choose([t2], "  Терминатор 2:  Судный день! ")[0] is t2


def test_choose_two_exact_returns_choices():
    picked, options = choose([DUNE_84, DUNE_21, DUNE_PART2], "Дюна")
    assert picked is None and options == [DUNE_84, DUNE_21]


def test_choose_year_filter_picks_one():
    picked, _ = choose([DUNE_84, DUNE_21], "Дюна", year=2021)
    assert picked is DUNE_21


def test_choose_kind_filter():
    show = {"id": 5, "type": "tv", "title": "Дюна", "original_title": "Dune", "year": "2021"}
    assert choose([DUNE_21, show], "Дюна", kind="tv")[0] is show
    assert choose([DUNE_21, show], "Дюна", kind="movie")[0] is DUNE_21
    assert choose([DUNE_21, show], "Дюна")[0] is None


def test_choose_no_exact_returns_all():
    items = [DUNE_PART2, DUNE_84]
    picked, options = choose(items, "Дюн")
    assert picked is None and options == items
    assert choose([], "x") == (None, [])


def _item(i, title, original="", year="2020"):
    return {"id": i, "type": "tv", "title": title, "original_title": original, "year": year}


def test_choose_single_candidate_plays():
    only = _item(276161, "Истинное образование", "참교육", "2026")
    picked, options = choose([only], "истинное образование сериал")
    assert picked is only
    assert choose([only], "совсем другое")[0] is only


def test_choose_unique_partial_match():
    true_edu = _item(1, "Истинное образование")
    other = _item(2, "Ганнибал", "Hannibal")
    assert choose([true_edu, other], "истинное образование сериал")[0] is true_edu
    # the query inside one title only
    assert choose([true_edu, other], "истинное")[0] is true_edu
    # an exact match beats a partial one (rule a)
    plain = _item(3, "Образование")
    assert choose([true_edu, plain], "образование")[0] is plain


def test_choose_several_partials_still_ask():
    a, b, c = _item(1, "Истинное образование"), _item(2, "Образование чувств"), _item(3, "Ганнибал")
    picked, options = choose([a, b, c], "образование")
    assert picked is None and options == [a, b]
