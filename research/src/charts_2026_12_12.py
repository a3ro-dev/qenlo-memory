"""Draw the LLM-free retrieval chart for research/RESULTS-2026-12-12.md.

    python research/src/charts_2026_12_12.py

Writes docs/img/llm-free-retrieval.png. The numbers are the shipped-ranker rows and the
published rows of RESULTS-2026-12-12.md; the script checks that each one still appears there.
"""

import pathlib

import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt  # noqa: E402

ROOT = pathlib.Path(__file__).resolve().parents[2]
DOC = ROOT / "research/RESULTS-2026-12-12.md"
OUT = ROOT / "docs/img/llm-free-retrieval.png"
INK, INK2, GRID = "#191919", "#666666", "#e5e5e5"

AHEAD, TIE, BEHIND = "#257de0", "#9c9c9c", "#f47230"
TIE_POINTS = 0.5  # gaps smaller than this are drawn as ties

LME = {  # LongMemEval-S cleaned, 470 questions; qenlo-memory with bge-small-en-v1.5
    "R_any@5": {"qenlo-memory (shipped ranker)": 98.94, "mnemoteca (published)": 99.2,
                "alirng/recall (published)": 98.7, "dig (published)": 98.0},
    "R_all@5": {"qenlo-memory (shipped ranker)": 92.34, "alirng/recall (published)": 90.6},
    "R_all@10": {"qenlo-memory (shipped ranker)": 97.23, "alirng/recall (published)": 95.5},
    "NDCG@10": {"qenlo-memory (shipped ranker)": 94.81, "mnemoteca (published)": 94.9,
                "alirng/recall (published)": 94.2, "dig (published)": 92.1},
}
LOCOMO = {  # LoCoMo categories 1-4, 1,536 questions; qenlo-memory with bge-base-en-v1.5
    "hit@5": {"qenlo-memory (shipped ranker)": 91.34, "alirng/recall (published)": 92.1,
              "dig (published)": 91.3},
    "recall@5": {"qenlo-memory (shipped ranker)": 85.31, "dig (published)": 85.3},
    "NDCG@10": {"qenlo-memory (shipped ranker)": 79.00, "dig (published)": 78.9},
}


def check():
    text = DOC.read_text(encoding="utf-8")
    for table in (LME, LOCOMO):
        for metric in table.values():
            for value in metric.values():
                assert f"{value:g}" in text or f"{value:.2f}" in text, value


def rows():
    out = []
    for bench, table in (("LongMemEval-S", LME), ("LoCoMo", LOCOMO)):
        for metric, values in table.items():
            ours = values["qenlo-memory (shipped ranker)"]
            name, best = max(((s, v) for s, v in values.items() if not s.startswith("qenlo")), key=lambda x: x[1])
            out.append((f"{bench}  {metric}", ours, best, name.replace(" (published)", "")))
    return out


def main():
    check()
    OUT.parent.mkdir(parents=True, exist_ok=True)
    data = rows()
    fig, ax = plt.subplots(figsize=(10, 4.6), dpi=150)
    for y, (label, ours, best, name) in enumerate(data):
        gap = ours - best
        colour = TIE if abs(gap) < TIE_POINTS else AHEAD if gap > 0 else BEHIND
        ax.barh(y, gap, height=0.55, color=colour)
        side = 1 if gap >= 0 else -1
        ax.annotate(f"{gap:+.2f}  ({ours:.2f} vs {name} {best:g})", (gap, y), xytext=(6 * side, 0),
                    textcoords="offset points", va="center", ha="left" if gap >= 0 else "right",
                    fontsize=8, color=INK2)
    ax.axvline(0, color=INK2, linewidth=0.8)
    ax.set_yticks(range(len(data)), [d[0] for d in data])
    ax.invert_yaxis()
    ax.set_xlim(-3.2, 3.2)
    ax.set_xlabel("qenlo-memory minus the best published LLM-free number, in percentage points", color=INK2, fontsize=9)
    for side in ("top", "right", "left"):
        ax.spines[side].set_visible(False)
    ax.spines["bottom"].set_color(GRID)
    ax.tick_params(colors=INK2, labelsize=9, left=False)
    ax.xaxis.grid(True, color=GRID, linewidth=0.8)
    ax.set_axisbelow(True)
    handles = [plt.Rectangle((0, 0), 1, 1, color=AHEAD, label="ahead by half a point or more"),
               plt.Rectangle((0, 0), 1, 1, color=TIE, label="within half a point (a tie)"),
               plt.Rectangle((0, 0), 1, 1, color=BEHIND, label="behind by half a point or more")]
    ax.legend(handles=handles, frameon=False, fontsize=9, loc="lower right")
    fig.suptitle("Retrieval with no LLM anywhere: qenlo-memory against the best published number per metric",
                 color=INK, fontsize=11.5, x=0.01, ha="left")
    fig.text(0.01, 0.01, "Shipped ranker, CPU embeddings: bge-small-en-v1.5 on LongMemEval-S (cleaned, 470 questions), "
             "bge-base-en-v1.5 on LoCoMo (1,536 questions).\nPublished numbers use their own embedders and, "
             "on LongMemEval-S, mostly the original file, so gaps under half a point are drawn grey, as ties.",
             fontsize=7.5, color=INK2)
    fig.tight_layout(rect=(0, 0.07, 1, 0.94))
    fig.savefig(OUT)
    print(OUT)


if __name__ == "__main__":
    main()
