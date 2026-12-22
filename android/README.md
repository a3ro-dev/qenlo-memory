# qenlo-memory for Android

A phone app that keeps one memory for all the AI apps you use: ChatGPT, Gemini, Claude, Perplexity, Copilot, Meta AI,
DeepSeek, Grok and Le Chat. You save things into it from any of them, and pull the right memories back into any of
them, so you stop repeating yourself to each assistant.

Everything stays on the phone. The app has no internet permission, and the embedding model runs on the device.

## Updates

Use **Profile → View releases** for the signed APK or **Add to Obtainium** for update alerts. Both actions open a separate app. Android checks the signing key before replacing an installed app. A debug build can have a different key. Uninstalling deletes its memories. Read the [upgrade guide](../docs/updates.md#android) first.

## How it connects to each AI app

No phone AI app lets another app read its chats or add memory to it directly, so qenlo-memory uses the doors Android
gives every app. All of them start with a tap by you; nothing is logged in the background.

| Way in | What you do | What happens |
| --- | --- | --- |
| **Share** | In any AI app, share an answer (or any text) to qenlo-memory | Saves it as a memory, tagged with the app it came from. Shows what it may be replacing. |
| **Text selection** | Select text, then pick *Remember* or *Recall* from the menu | *Remember* saves the selection. *Recall* finds the matching memories and, where the box is editable, puts them back in your message. |
| **Bubble** (opt-in) | Turn it on in Accessibility settings, after a screen that says exactly what it reads | A small pill shows only while an AI app is in front. Tap it and qenlo-memory reads what you've typed, shows the best memories with tick boxes, and adds the ones you pick to your message. |
| **Profile** | Open the Profile tab and tap *Copy and open* | Copies your "About me" memories as a short profile and opens that app, so you paste it into its custom instructions or saved info. |

### What can't be done, and why

- **Reading your chats automatically.** Android doesn't give other apps that access, and OpenAI's terms forbid
  programmatic extraction of output. The app never scrapes a conversation.
- **ChatGPT and Gemini calling qenlo-memory themselves (MCP).** ChatGPT only takes custom MCP servers on the web, not in its
  phone app. Gemini's custom apps are US-only for now. Claude does support custom connectors on its phone app, once
  added on the web, but that needs a hosted server: that's the separate qenlo-memory MCP server work, not this app.
- **The bubble's limits.** It only reads the text box you're typing in, and only when you tap it. Some apps draw their
  input box in a way accessibility can't edit; there qenlo-memory copies the memories so you can paste them. Gemini lives
  inside the Google app on many phones, so the bubble also shows in Google Search.
- **The text-selection menu** is drawn by each app. A few apps hide third-party actions from it; Share still works there.
- Google Play requires a prominent disclosure and consent for an accessibility service like the bubble. The app has
  that screen, but **this PR doesn't publish anything**; a Play listing would also need Google's accessibility declaration.

## The memory engine

`engine/` is a port of `src/qenlo_memory/store.py` to plain Kotlin, so it runs on Android and its tests run on any JVM:

- **Recall**: the same three channels and weights as the desktop store. Meaning (cosine over the top 64, min-max
  scaled), exact words (SQLite FTS5's BM25 with the same Porter tokenizer, stop words and phrase matching), and a time
  window for questions like "what did I say last week". Base score = 0.5 meaning + 0.5 words + 0.4 time.
  Starting in 0.7.0 the top hit stays first and close matches can earn up to 12% extra for missing query terms.
- **Remember**: the same rules for secrets (redacted), duplicates, keys, replacing an old version, related memories,
  contradictions, and "contested" marking.
- **Embeddings**: bge-small-en-v1.5 made 8-bit (34 MB) with ONNX Runtime, on the phone's CPU.

### How we know it matches the desktop store

The tests compare the Kotlin port against the Python code and SQLite itself, on 410 texts (edge cases plus LongMemEval turns):

| Check | Result |
| --- | --- |
| FTS5 tokens and stems (vs SQLite's fts5vocab) | all 410 texts identical |
| BM25 scores (vs SQLite) | 66 queries, every score within 1e-9 |
| Tokenizer (vs Hugging Face tokenizers) | 302 texts identical |
| Embeddings (vs Python ONNX Runtime, same model and machine) | 24 texts, cosine > 0.99999 |
| Time windows, secret redaction, contradiction check (vs store.py) | 23, 9 and 48 cases identical |

The 8-bit model's vectors shift slightly between CPUs (cosine about 0.999 between my machine and GitHub's), so
CI computes Python's reference vectors on its own machine with `scripts/reference_vectors.py`.

The parity tests are deliberately breakable: changing BM25's k1 from 1.2 to 1.25 makes them fail.

**Updates** (product.py's test: 20 facts that change, among 200 others):

| Mode | Newest version first | Old version first | Old version shown as related |
| --- | --- | --- | --- |
| Append only | 9 of 20 (8 on one GitHub runner) | 11 of 20 (12) | 19 of 20 |
| Replace | 20 of 20 | 0 | 19 of 20 |
| Key | 20 of 20 | 0 | 20 of 20 |

"Related" uses a cosine threshold of **0.80** for this model. It was measured, not picked: the lowest old-vs-new pair
was 0.744, random pairs of LongMemEval turns have a p99 of 0.756, and at 0.80 only 0.5% of random pairs cross it
while 19 of 20 real updates still do.

### LongMemEval-S retrieval

The recorded JVM run of the Kotlin engine with the app's 8-bit bge-small-en-v1.5 model reached **93.5% R_all@5**
after the first 200 of 470 answerable questions in the cleaned dataset. That progress figure is the share of questions
where all evidence sessions were in the top five. The run stopped before the harness printed its final metrics.
A full-suite result and on-device measurements are still pending.

Download the [cleaned LongMemEval-S JSON](https://huggingface.co/datasets/xiaowu0162/longmemeval-cleaned/resolve/main/longmemeval_s_cleaned.json),
then run from `android/` with the model assets prepared.

```sh
./gradlew :engine:bench -Pargs="/path/to/longmemeval_s_cleaned.json app/src/main/assets/model 200"
```

Use `0` in place of `200` to run all answerable questions. The harness indexes the non-empty turns, skips duplicate
texts, and ranks each session by its best matching turn. The final JSON reports R_any, R_all, and NDCG at 3, 5, and 10.

## Building it

```sh
cd android
python scripts/prepare_model.py      # downloads BAAI's model (sha256-checked) and makes the 8-bit copy
./gradlew :engine:test               # engine tests; set QENLO_MODEL_DIR=app/src/main/assets/model for the embedding ones
./gradlew :app:assembleDebug         # the APK, in app/build/outputs/apk/debug/
./gradlew :app:testDebugUnitTest     # Compose and Robolectric regression tests
./gradlew :app:recordRoborazziDebug  # pictures of every screen, in app/build/outputs/roborazzi/
```

The `:app` module only loads when an Android SDK is installed, so the engine builds and tests without one.
GitHub Actions (`.github/workflows/android.yml`) builds the APK and uploads it with the screenshots.

To run the real save and recall smoke test with the packaged model and Android SQLite, connect an arm64 or x86_64
Android device or emulator and run `./gradlew :app:connectedDebugAndroidTest`. The test writes a uniquely named
sample memory to the debug app's database.

## What's next

- Use the Rust qenlo core through the NDK instead of the Kotlin port, once 1.0's core settles.
- Connect to the hosted qenlo-memory MCP server, so Claude (and ChatGPT/Gemini where they allow it) can call your memory directly.
- Export and import, to move memories between the phone and the desktop.
