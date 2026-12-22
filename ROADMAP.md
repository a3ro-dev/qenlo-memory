# Roadmap

This is the to-do list for the next working sessions on qenlo-memory. The [0.7.0 changes](research/multi-agent-0.7.md) are implemented. Benchmark comparisons are still pending.

## Next goal: multi-session and temporal questions

Aero's words, 12 Dec 2026: "the next sessions, the goal will be to increase multi-agent scores and the temporals." The weakest LongMemEval-S question types are the ones that need evidence from several sessions and the ones that need reasoning about time, so this note reads "multi-agent" as LongMemEval's multi-session type.

Where those two types stand with the December 12 ranker (`recall_prod`, bge-small-en-v1.5, R_all@5 on all 470 questions, from `research/data/results.jsonl`):

| Question type | R_all@5 |
| --- | ---: |
| multi-session | 86.8 |
| temporal-reasoning | 84.3 |
| every other type | 100.0 |

- [ ] Raise R_all@5 on multi-session questions above 86.8.
- [ ] Raise R_all@5 on temporal-reasoning questions above 84.3.
- [ ] Keep the other four types at 100 and keep overall R_any@5 at 98.9 or better while doing it.
- [ ] Maybe add a graph as well (Aero's idea, still open: a chart of these two scores over time, or a graph-based memory structure; decide when we pick this up).

## Not planned for now

The current retrieval results are good enough to leave alone until we come back to the goal above. Work in the meantime goes to Qenlo, the core database.
