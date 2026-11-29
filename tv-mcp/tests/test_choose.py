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
