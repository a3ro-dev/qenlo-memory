# Multi-agent memory in 0.7

Two failures look similar in a short briefing. A query about deployment and rollback can return five descriptions of deployment. A busy agent can also write fifteen notes after a reviewer left one important observation. The first is about evidence coverage. The second is about who gets heard.

## What changed

- **Recall** keeps the highest fused hit first. Within the first 32 candidates, it rewards exact query words still missing from the selected notes. A single note can gain at most 12% of its base score. The bonus shrinks as terms are covered. Scores stay in descending order. The same agent can supply every hit. The rule reads only the first 4,096 characters per candidate, including the key. It uses no question labels, additional embedding calls or LLM.
- **Handoffs** keep task matches first. Pending notes leave the keyword search before its limit and leave all channels before scoring. The recent section interleaves the last 64 eligible project notes by author, with up to 15 entries after removing task matches. Plain `recent` is still chronological. Long-term notes are scoped before their limit.
- **Conflict checks** consider up to 64 vector neighbors and recheck their project and current status before picking three suggestions. The similarity threshold is unchanged. Use conditional writes for competing updates to the same key. Semantic conflict detection can still miss simultaneous inserts.
- **Simultaneous requests** for the same prefixed text share one unfinished Ollama embedding job per embedder. Success and failure both remove the job. Each caller performs a fresh search. Readers wait for the SQLite writer transaction to finish, including any rollback. A retired row found through an earlier vector search is dropped before fusion.

The 12% cap, pool sizes and text cutoff are engineering choices. The ranker cannot infer that two synonyms describe the same concept, guarantee an answer for every subquestion, or recover an absent candidate. Dense search still has a global limit of 64 per kind before project and author filtering. Waiting for a write may increase read latency. A project remains a filter within a tenant.

## Evidence behind the choices

These papers address different tasks and use different readers. The notes summarize the relevant mechanisms and limitations. None measures this release.

### Shared state and handoffs

1. [COLLABMEM](https://aclanthology.org/2026.emnlp-main.1194/) separates finding a fact from finding its writer. Its controlled scenarios motivate preserving attribution through updates.
2. [HiCoMER](https://aclanthology.org/2026.emnlp-main.2551/) tracks validity at retrieval and update time. Its biomedical setting has an authority hierarchy that coding agents here do not have.
3. [Governed Shared Memory](https://arxiv.org/abs/2606.24535) probes scope, time, provenance and propagation separately. Its reported interaction between deduplication and contradiction checks argues for sharing only computation across requests.
4. [Governed Collaborative Memory](https://arxiv.org/abs/2605.04264) distinguishes shared decisions from candidate records. This is a design argument for keeping reviewable notes out of default context.
5. [Collaborative Memory](https://arxiv.org/abs/2505.18279) filters fragments according to provenance and permissions. Qenlo applies eligibility before scoring without turning project labels into access control.
6. [RoMem](https://arxiv.org/abs/2612.17124) stores owner-attributed segments and collaboration traces. Author interleaving uses the provenance already present on each note.
7. [G-Memory](https://arxiv.org/abs/2506.07398) combines distilled insights with interaction traces. Its expansion study warns about noise from additional related tasks.
8. [Scaling Teams or Scaling Time?](https://arxiv.org/abs/2604.03295) compares local, shared and hybrid memory and distinguishes knowledge of teammates from task experience.
9. [Why Do Multi-Agent LLM Systems Fail?](https://arxiv.org/abs/2503.13657) identifies ignored inputs, withheld information and lost history as separate coordination failures.
10. [Meta PARTNR](https://ai.meta.com/research/publications/partnr-a-benchmark-for-planning-and-reasoning-in-embodied-multi-agent-tasks/) compares centralized and decentralized planning under partial observation. A handoff should make other agents' work visible. Its embodied tasks differ from coding.
11. [AutoGen](https://arxiv.org/abs/2308.08155) coordinates dynamically selected speakers through a shared conversation. Recent context must remain useful when speakers contribute at different rates.
12. [MetaGPT](https://arxiv.org/abs/2308.00352) uses a shared message pool and subscriptions. Task-specific evidence gets priority over general activity.
13. [LatentMem](https://arxiv.org/abs/2602.03036) studies role conditioning and the size of the memory supplied to agents. The local implementation keeps explicit, inspectable text.
14. [Multi-Agent Memory from a Computer Architecture Perspective](https://arxiv.org/abs/2603.10062) distinguishes computational reuse from agent memory access. Embeddings can be shared without caching answers.
15. [MIRIX](https://arxiv.org/abs/2507.07957) routes active retrieval across specialized memory types. Handoffs keep separate task, recent and long-term sections.
16. [A-TMA](https://arxiv.org/abs/2607.01935) distinguishes support for a fact from support for its current state. Superseded notes remain accessible through history.

### Retrieving several pieces of evidence

17. [LongMemEval](https://arxiv.org/abs/2410.10813) compares sessions, rounds and extracted facts. Keeping turns individually searchable helps preserve details across sessions.
18. [LoCoMo](https://arxiv.org/abs/2402.17753) reports that adding observations can dilute evidence. A larger context alone cannot guarantee better answers.
19. [EdgeMem](https://arxiv.org/abs/2609.05553) combines episode, co-occurrence and time anchors with source turns. Its distinct-session floor did poorly in [our earlier experiment](experiments/E3-episode/analysis.md).
20. [MemMA](https://aclanthology.org/2026.emnlp-main.2339/) diagnoses repetitive retrieval that leaves an information gap. Missing words approximate one observable kind of gap.
21. [AMA](https://aclanthology.org/2026.findings-acl.152/) separates construction, retrieval, judgment and refresh across granularities. This release leaves changes to durable facts explicit.
22. [A-Mem](https://arxiv.org/abs/2502.12110) uses learned links between similar notes. Text overlap is a weaker local signal that requires no stored graph.
23. [Mem0](https://arxiv.org/abs/2504.19413) compares text and graph memory on multi-hop questions. Its results give no general reason to replace individual text notes with a graph.
24. [HotpotQA](https://arxiv.org/abs/1809.09600) distinguishes comparison questions from those with an implicit bridge. Explicitly named alternatives are the better fit for term coverage.
25. [Multi-Hop Dense Retrieval](https://arxiv.org/abs/2009.12756) conditions another retrieval step on a prior passage. The bounded rule here cannot discover a missing bridge outside the candidate set.
26. [Meta Dense Passage Retrieval](https://ai.meta.com/research/publications/dense-passage-retrieval-for-open-domain-question-answering/) studies dense retrieval alongside BM25. Both channels remain in the base score.
27. [Lost in the Middle](https://arxiv.org/abs/2307.03172) varies evidence position and distractors. The strongest task hit keeps its position even when another note adds new terms.

## Systems checked after the papers

- [Mem0](https://github.com/mem0ai/mem0/blob/main/mem0/memory/main.py) scopes retrieval by explicit identity fields. Qenlo rechecks the current row before letting a hit affect the score range.
- [Graphiti](https://github.com/getzep/graphiti/blob/main/graphiti_core/search/search_utils.py) implements rank fusion and pairwise similarity penalties. [LangChain](https://github.com/langchain-ai/langchain/blob/master/libs/core/langchain_core/vectorstores/utils.py) starts with the strongest match and recomputes redundancy against selected hits. Here the changing signal is uncovered query terms, so no candidate embedding matrix is needed.
- [Qdrant](https://github.com/qdrant/qdrant/blob/master/lib/collection/src/grouping/group_by.rs) separates group count from group size. Author grouping applies only to recent work, where relevance scores are unavailable.
- [G-Memory](https://github.com/bingreeky/GMemory) and [MIRIX](https://github.com/Mirix-AI/MIRIX) describe richer role and memory structures. This change reuses existing authors and kinds.

The [earlier whole-session readout](experiments/E7-adaptive/protocol.md) also changed the prompt and embedder. Its results do not isolate the effect of session size. For a future comparison, keep the embedder, inputs and reader fixed and compare `recall_prod` with `recall_base`. Measure all-support recall separately from first-hit accuracy, and handoff coverage separately from concurrent latency. No new benchmark scores are reported here.
