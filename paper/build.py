"""Build the qenlo-memory benchmark paper.

Reads research/data/results.jsonl, draws the figures and fills the tables in
paper/paper.src.html. Output goes to site/public/paper/, so the website build
serves it at /qenlo-memory/paper/.

    python3 paper/build.py
"""

import json
import pathlib
import re

import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt  # noqa: E402
from matplotlib import font_manager  # noqa: E402

ROOT = pathlib.Path(__file__).resolve().parents[1]
OUT = ROOT / "site/public/paper"
FIG = OUT / "figures"
FIG.mkdir(parents=True, exist_ok=True)

INK, INK2, GRID = "#191919", "#666666", "#e6e6e6"
BLUE, ORANGE, AQUA, YELLOW, MAGENTA, GREEN = "#257de0", "#f47230", "#00b894", "#f2a600", "#ee7fac", "#008a17"

# Published LLM-free retrieval numbers, as each project reports them. They used
# their own embedders and sometimes the original LongMemEval-S file.
PUBLISHED = {
    "lme": {
        "mnemoteca": {"R_any@5": 99.2, "NDCG@10": 94.9},
        "alirng/recall": {"R_any@5": 98.7, "R_all@5": 90.6, "R_all@10": 95.5, "NDCG@10": 94.2},
        "dig": {"R_any@5": 98.0, "NDCG@10": 92.1},
        "MemPalace": {"R_any@5": 96.6},
        "EdgeMem": {"R_all@10": 93.83, "NDCG@10": 92.80},
        "MemGAS": {"R_all@10": 94.47, "NDCG@10": 89.96},
    },
    "locomo": {
        "alirng/recall": {"hit@5": 92.1},
        "dig": {"hit@5": 91.3, "recall@5": 85.3, "NDCG@10": 78.9},
    },
}
EMBEDDER = {"mnemoteca": "jina-v5-nano", "alirng/recall": "nomic-embed-text", "dig": "MiniLM / nomic-embed-text",
            "MemPalace": "MiniLM", "EdgeMem": "none (BM25)", "MemGAS": "as reported by EdgeMem"}
SYSCOLOR = {"mnemoteca": ORANGE, "alirng/recall": AQUA, "dig": YELLOW, "MemPalace": MAGENTA, "EdgeMem": GREEN, "MemGAS": INK2}
SUITE = {"lme": "lme-all-470", "locomo": "locomo-sessions-c1-4"}
MODELS = {"all-minilm-l6-v2": "all-MiniLM-L6-v2 (22M)", "bge-small-en-v1.5": "bge-small-en-v1.5 (33M)",
          "bge-base-en-v1.5": "bge-base-en-v1.5 (110M)",
          "snowflake-arctic-embed-s": "snowflake-arctic-embed-s (33M, the default)",
          "snowflake-arctic-embed:33m": "snowflake-arctic-embed:33m (the default, via ollama)"}
TIE = 0.5  # a gap smaller than this many points counts as a tie


EXPECTED_N = {"lme-all-470": 470, "locomo-sessions-c1-4": 1536}  # questions in a complete run


def load():
    rows = {}
    for line in open(ROOT / "research/data/results.jsonl", encoding="utf-8"):
        d = json.loads(line)
        if "suite" not in d:
            continue
        if d.get("n", 0) < EXPECTED_N.get(d["suite"], 0):
            continue  # a partial run must not replace a complete one
        rows[(d["suite"], d["ranker"], d["model"], d.get("time_weight"))] = d  # later rows replace earlier ones
    return rows


R = load()


SHIPPED_TW, EARLIER_TW = 0.4, 0.25  # time-window weight in recall's fusion: shipped since 18 Dec, and before


def row(bench, ranker, model, tw=None):
    if ranker == "recall_prod" and tw is None:
        tw = SHIPPED_TW
    return R[(SUITE[bench], ranker, model, tw)]


DEFAULT = "snowflake-arctic-embed-s"  # the store's default embedder; the headline uses it on both benchmarks
SHIP = {"lme": row("lme", "recall_prod", DEFAULT), "locomo": row("locomo", "recall_prod", DEFAULT)}
HELDOUT = json.loads((ROOT / "research/data/heldout/result_joint.json").read_text())


def style():
    for f in (ROOT / "site/public/paper/fonts").glob("*.ttf"):
        font_manager.fontManager.addfont(str(f))
    plt.rcParams.update({
        "font.family": ["Inter", "DejaVu Sans"], "font.size": 9, "svg.fonttype": "path",
        "axes.edgecolor": "#bdbdbd", "axes.labelcolor": INK2, "xtick.color": INK2, "ytick.color": INK,
        "axes.spines.top": False, "axes.spines.right": False, "axes.grid": True, "grid.color": GRID,
        "grid.linewidth": 0.8, "axes.axisbelow": True, "figure.dpi": 100,
    })


def save(fig, name):
    fig.savefig(FIG / f"{name}.svg", bbox_inches="tight", pad_inches=0.04)
    fig.savefig(FIG / f"{name}.png", dpi=200, bbox_inches="tight", pad_inches=0.04)
    plt.close(fig)


def comparisons():
    out = []
    for bench, label in (("lme", "LongMemEval-S"), ("locomo", "LoCoMo")):
        metrics = ["R_any@5", "R_all@5", "R_all@10", "NDCG@10"] if bench == "lme" else ["hit@5", "recall@5", "NDCG@10"]
        for m in metrics:
            ours = SHIP[bench][m]
            others = [(s, v[m]) for s, v in PUBLISHED[bench].items() if m in v]
            best = max(others, key=lambda x: x[1])
            out.append({"bench": label, "metric": m, "ours": ours, "others": others, "best": best,
                        "gap": round(ours - best[1], 2)})
    return out


CMP = comparisons()


def fig_gap():
    fig, ax = plt.subplots(figsize=(6.4, 3.3))
    labels = [f"{c['bench']}  {c['metric']}" for c in CMP]
    ys = list(range(len(CMP)))[::-1]
    ax.axvspan(-TIE, TIE, color="#f1f1ef", zorder=0)
    ax.axvline(0, color=INK, linewidth=1)
    gaps = [c["ours"] - v for c in CMP for _, v in c["others"]]
    lo, hi = min(-1.2, min(gaps) - 0.3), max(2.6, max(gaps) + 0.3)
    seen = set()
    for y, c in zip(ys, CMP):
        for s, v in c["others"]:
            d = c["ours"] - v
            ax.scatter([d], [y], s=34, color=SYSCOLOR[s], edgecolor="white", linewidth=0.8, zorder=3,
                       label=s if s not in seen else None)
            seen.add(s)
        g = c["gap"]
        word = "higher" if g >= TIE else "lower" if g <= -TIE else "level"
        ax.text(hi + 0.15, y, (f"{abs(g):.2f} above the best" if word == "higher" else f"{abs(g):.2f} below the best") if word != "level" else f"level with the best ({g:+.2f})",
                va="center", fontsize=7.6, color=INK2)
    ax.set_yticks(ys, labels)
    ax.set_xlim(lo, hi)
    ax.set_ylim(-0.7, len(CMP) - 0.3)
    ax.set_xlabel("qenlo-memory minus the published number, in points (right means qenlo-memory is higher)")
    ax.grid(axis="y", visible=False)
    ax.text(0.52, len(CMP) - 0.45, "tie band ±0.5", ha="left", fontsize=7, color=INK2)
    ax.legend(loc="upper center", bbox_to_anchor=(0.5, -0.2), ncol=4, frameon=False, fontsize=8, handletextpad=0.2)
    save(fig, "fig1-gaps")


def fig_ablation():
    steps = [("dense", "Vectors only"), ("hybrid_rrf", "Vectors + BM25, rank fusion"),
             ("time_interp", "+ time window, score fusion"), ("recall_prod", "All three, time weight 0.25")]
    fig, axes = plt.subplots(1, 2, figsize=(6.6, 2.3), sharey=True)
    for ax, (bench, metric, title) in zip(axes, (("lme", "R_all@5", "LongMemEval-S, R_all@5"),
                                                ("locomo", "hit@5", "LoCoMo, hit@5"))):
        vals = [row(bench, r, "all-minilm-l6-v2", EARLIER_TW if r == "recall_prod" else None)[metric] for r, _ in steps]
        ys = list(range(len(steps)))[::-1]
        ax.barh(ys, vals, height=0.62, color=["#c4c4c4"] * 3 + [BLUE])
        for y, v in zip(ys, vals):
            ax.text(v + 0.3, y, f"{v:.1f}", va="center", fontsize=8, color=INK)
        lo = min(vals) - 6
        ax.set_xlim(lo, 100)
        ax.set_title(title, fontsize=9, color=INK, loc="left")
        ax.grid(axis="y", visible=False)
        ax.set_yticks(ys, [s for _, s in steps])
    fig.supxlabel("Score, all-MiniLM-L6-v2 embeddings (axis does not start at zero)", fontsize=8, color=INK2, y=0.1)
    fig.tight_layout(w_pad=1.2, rect=(0, 0.1, 1, 1))
    save(fig, "fig2-ablation")


TYPE_ORDER = ["single-session-user", "single-session-assistant", "single-session-preference", "knowledge-update",
              "temporal-reasoning", "multi-session"]


def fig_types():
    lme = SHIP["lme"]["R_all@5_by_type"]
    loc = SHIP["locomo"]["hit@5_by_cat"]
    fig, axes = plt.subplots(1, 2, figsize=(6.6, 2.5), gridspec_kw={"width_ratios": [1.35, 1]})
    ax = axes[0]
    ys = list(range(len(TYPE_ORDER)))[::-1]
    vals = [lme[t] for t in TYPE_ORDER]
    ax.barh(ys, vals, height=0.62, color=[ORANGE if v < 90 else BLUE for v in vals])
    for y, v in zip(ys, vals):
        ax.text(v - 1, y, f"{v:.1f}", va="center", ha="right", fontsize=8, color="white")
    ax.set_yticks(ys, [t.replace("single-session-", "single session, ").replace("-", " ") for t in TYPE_ORDER])
    ax.set_xlim(50, 100)
    ax.set_title("LongMemEval-S, R_all@5 by question type", fontsize=9, color=INK, loc="left")
    ax.grid(axis="y", visible=False)
    ax = axes[1]
    cats = ["c1", "c2", "c3", "c4"]
    ys = list(range(4))[::-1]
    vals = [loc[c] for c in cats]
    ax.barh(ys, vals, height=0.62, color=[ORANGE if v < 85 else BLUE for v in vals])
    for y, v in zip(ys, vals):
        ax.text(v - 1, y, f"{v:.1f}", va="center", ha="right", fontsize=8, color="white")
    ax.set_yticks(ys, [f"category {c[1]}" for c in cats])
    ax.set_xlim(50, 100)
    ax.set_title("LoCoMo, hit@5 by category", fontsize=9, color=INK, loc="left")
    ax.grid(axis="y", visible=False)
    fig.supxlabel("Score (axis starts at 50)", fontsize=8, color=INK2, y=0.1)
    fig.tight_layout(w_pad=1.5, rect=(0, 0.1, 1, 1))
    save(fig, "fig3-by-type")


def f(v):
    return "–" if v is None else f"{v:.2f}"


def table_lme():
    head = ["System", "Embedder", "R_any@5", "R_all@5", "R_all@10", "NDCG@10"]
    rows = []
    for ranker, model, tw, name in (("recall_prod", DEFAULT, SHIPPED_TW, "<b>qenlo-memory, shipped</b>"),
                                    ("recall_prod", DEFAULT, EARLIER_TW, "qenlo-memory, time weight 0.25"),
                                    ("recall_prod", "bge-small-en-v1.5", EARLIER_TW, "qenlo-memory, time weight 0.25"),
                                    ("recall_prod", "all-minilm-l6-v2", EARLIER_TW, "qenlo-memory, time weight 0.25"),
                                    ("time_interp_64", "bge-small-en-v1.5", None, "qenlo-memory, benchmark-only variant"),
                                    ("dense", DEFAULT, None, "qenlo-memory, vectors only")):
        d = row("lme", ranker, model, tw)
        rows.append([name, MODELS[model]] + [f(d[m]) for m in head[2:]])
    for s, v in PUBLISHED["lme"].items():
        rows.append([f"{s}, published", EMBEDDER[s]] + [f(v.get(m)) for m in head[2:]])
    return html_table(head, rows)


def table_locomo():
    head = ["System", "Embedder", "hit@5", "recall@5", "hit@10", "NDCG@10"]
    rows = []
    for ranker, model, tw, name in (("recall_prod", DEFAULT, SHIPPED_TW, "<b>qenlo-memory, shipped</b>"),
                                    ("recall_prod", "bge-base-en-v1.5", SHIPPED_TW, "qenlo-memory, shipped"),
                                    ("recall_prod", "bge-small-en-v1.5", SHIPPED_TW, "qenlo-memory, shipped"),
                                    ("recall_prod", "all-minilm-l6-v2", SHIPPED_TW, "qenlo-memory, shipped"),
                                    ("recall_prod", DEFAULT, EARLIER_TW, "qenlo-memory, time weight 0.25"),
                                    ("time_interp_64", "bge-base-en-v1.5", None, "qenlo-memory, benchmark-only variant")):
        d = row("locomo", ranker, model, tw)
        rows.append([name, MODELS[model]] + [f(d[m]) for m in head[2:]])
    for s, v in PUBLISHED["locomo"].items():
        rows.append([f"{s}, published", EMBEDDER[s] if s != "dig" else "nomic-embed-text"] +
                    [f(v.get(m)) for m in head[2:]])
    return html_table(head, rows)


def table_gaps():
    head = ["Benchmark", "Metric", "qenlo-memory", "Best published", "Gap", "Reading"]
    rows = []
    for c in CMP:
        g = c["gap"]
        word = "higher" if g >= TIE else "lower" if g <= -TIE else "tie"
        rows.append([c["bench"], c["metric"], f"{c['ours']:.2f}", f"{c['best'][1]:.1f} ({c['best'][0]})", f"{g:+.2f}", word])
    return html_table(head, rows)


def table_heldout():
    """Time weight 0.25 against 0.4 (chosen on both dev halves), on the held-out half of each benchmark."""
    head = ["Benchmark", "Metric", "Weight 0.25", "Weight 0.4", "Held-out test"]
    rows = []
    for bench, label in (("lme", "LongMemEval-S"), ("locomo", "LoCoMo")):
        h = HELDOUT[bench]
        for m in ("R_any@5", "R_all@5", "recall@5", "NDCG@10"):
            t = h["tests"][m]
            if "p" in t:
                test = f"+{t['gained']} / −{t['lost']} questions, McNemar p = {t['p']:{'.3f' if t['p'] < 0.01 else '.2f'}}"
            else:
                test = f"{t['diff']:+.2f} [{t['lo']:+.2f}, {t['hi']:+.2f}]"
            name = {"R_any@5": "R_any@5" if bench == "lme" else "hit@5", "R_all@5": "R_all@5"}.get(m, m)
            rows.append([f"{label}, {h['n_test']} questions" if m == "R_any@5" else "", name,
                         f"{h['test']['shipped'][m]:.2f}", f"{h['test']['dev_best'][m]:.2f}", test])
    return html_table(head, rows)


def html_table(head, rows):
    th = "".join(f"<th{' class=num' if i >= 2 else ''}>{h}</th>" for i, h in enumerate(head))
    body = "".join("<tr>" + "".join(f"<td{' class=num' if i >= 2 else ''}>{c}</td>" for i, c in enumerate(r)) + "</tr>"
                   for r in rows)
    return f'<div class="table-wrap"><table><thead><tr>{th}</tr></thead><tbody>{body}</tbody></table></div>'


KEEP_TOGETHER = ("snowflake-arctic-embed:33m", "snowflake-arctic-embed-s", "all-MiniLM-L6-v2",
                 "bge-small-en-v1.5", "bge-base-en-v1.5", "LongMemEval-S", "qenlo-memory", "LLM-free", "long-term")


def keep_together(html):
    """Wrap product and model names in nowrap spans so they do not split at hyphens."""
    def wrap(chunk):
        for name in KEEP_TOGETHER:
            chunk = chunk.replace(name, f'<span class="nw">{name}</span>')
        return chunk

    head, body = html.split("<body>", 1)
    body, tail = body.split("</body>", 1)
    parts = re.split(r"(<[^>]+>)", body)
    return head + "<body>" + "".join(p if p.startswith("<") else wrap(p) for p in parts) + "</body>" + tail


def main():
    style()
    fig_gap()
    fig_ablation()
    fig_types()
    src = (ROOT / "paper/paper.src.html").read_text(encoding="utf-8")  # the template is required
    for key, fn in (("lme", table_lme), ("locomo", table_locomo), ("gaps", table_gaps), ("heldout", table_heldout)):
        src = src.replace(f"<!--TABLE:{key}-->", fn())
    src = keep_together(src)
    (OUT / "index.html").write_text(src, encoding="utf-8")
    ahead = sum(c["gap"] >= TIE for c in CMP)
    behind = sum(c["gap"] <= -TIE for c in CMP)
    print({"comparisons": len(CMP), "ahead": ahead, "tie": len(CMP) - ahead - behind, "behind": behind})


if __name__ == "__main__":
    main()
