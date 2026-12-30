"""Print an offline FSRS-6 fixture for the JVM tests. Optional dependency: fsrs==6.3.0."""
from datetime import datetime, timedelta, timezone
from importlib.metadata import version

from fsrs import Card, Rating, Scheduler


def cases():
    # Day offsets are inputs, including long delays and returning a day after a lapse.
    yield "lapse", [0, 2, 13, 59, 222, 719, 720], "GGGGGAG"
    yield "late", [0, 9, 16, 36, 55, 65], "GHGHAG"
    yield "fragile", [0, 1, 2, 3, 4, 5, 9], "AAAAHGG"
    yield "hard", [0, 1, 6, 23, 73, 206, 207], "HGGGGAG"
    yield "recovery", [0, 1, 3, 9, 26, 70, 71], "AGGGGAG"
    yield "long", [0, 3, 100, 500, 2500, 10000, 20000, 58000], "GGGGGGGG"


def main():
    if version("fsrs") != "6.3.0":
        raise RuntimeError("Use fsrs==6.3.0 to regenerate the fixture")
    model = Scheduler(desired_retention=0.9, learning_steps=(), relearning_steps=(),
                      enable_fuzzing=False, maximum_interval=36500)
    start = datetime(2026, 1, 1, tzinfo=timezone.utc)
    choices = {"A": Rating.Again, "H": Rating.Hard, "G": Rating.Good}
    print("case", "day", "rating", "stability", "difficulty", "days", sep="\t")
    for name, days, answers in cases():
        card = Card(card_id=1)
        for offset, answer in zip(days, answers, strict=True):
            now = start + timedelta(days=offset)
            rating = choices[answer]
            card, _ = model.review_card(card, rating, review_datetime=now)
            print(name, offset, rating.name, card.stability, card.difficulty, (card.due - now).days, sep="\t")


if __name__ == "__main__":
    main()
