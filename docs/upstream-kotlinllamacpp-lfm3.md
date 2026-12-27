# Upstream issue draft — LFM3 support in `ljcamargo/kotlinllamacpp`

**Title:** Support LFM3 models (sync vendored `lib/` with current `Vali-98/cui-llama.rn` / llama.cpp v0.8.0)

**Repo:** https://github.com/ljcamargo/kotlinllamacpp

---

## Problem

Loading any Liquid AI **LFM3** GGUF model through `llamacpp-kotlin` (latest Maven
Central release `0.5.3`, commit `43171be`) fails immediately:

```text
llama_model_load: error loading model: error loading model architecture: unknown model architecture: 'lfm3'
loadModel:240 unable to load model
```

The architecture table is compiled into the prebuilt native libraries, so this
cannot be fixed from Kotlin or by choosing different `LlamaContext` params.

## What I verified

- The prebuilt `.so` files in `llamacpp-kotlin-0.5.3.aar` contain `lfm2` and
  `lfm2moe`, but **no `lfm3`** string across ABIs.
- This repo's vendored native tree
  `llamaCpp/src/main/cpp/lib/models/` contains `lfm2.cpp` but no `lfm3.cpp`
  (and `llama-arch.cpp` has no `LLM_ARCH_LFM3` entry).
- Upstream **`Vali-98/cui-llama.rn` main already supports LFM3**:
  - commit `47588230` — *"feat: sync llama.cpp to v0.8.0 & port its new decision models (#423)"* (2026-10-30)
  - commit `e1e725d6` — *"chore: new release artifacts"* (2026-10-30)
  - has `vendor/llama.cpp/src/models/lfm3.cpp`, `lfm3vl.cpp`, and
    `{ LLM_ARCH_LFM3, "lfm3" }` in `vendor/llama.cpp/src/llama-arch.cpp`
    (plus the related LFM3 cases there).

So the engine already supports LFM3 upstream; the native tree in this library is
just a stale snapshot of `cui-llama.rn`.

## Why this is a real sync, not a one-line update

I inspected the diff between the current vendored tree and current
`cui-llama.rn`; the wrapper API and layout changed:

- `cui-llama.rn` moved llama.cpp under `vendor/llama.cpp/` and added
  `cpp/rn-decision.{h,cpp}`; `rn-llama.h` now includes/needs it.
- Wrapper APIs grew substantially: `cpp/rn-llama.h` ~6.3 KB -> ~12.5 KB,
  `cpp/rn-completion.cpp` ~30 KB -> ~94 KB, plus changed slot/state-cache and
  draft-model fields.
- `jni.cpp` and the local `load-error-and-logging.patch` currently depend on
  `llama_rn_context::load_error`, which no longer exists in the new
  `rn-llama.h`.
- `scripts/sync_llamacpp.sh` assumes the old layout (llama sources directly in
  `cpp/`), so it needs updating along with the sync.
- Local patches still need re-validation/re-basing:
  - `llamaCpp/patches/load-error-and-logging.patch`
  - `llamaCpp/patches/tiyat-pretokenizer.patch`

## Suggested fix

1. Sync `llamaCpp/src/main/cpp/lib/` from current `Vali-98/cui-llama.rn` main
   (updating the sync/staging flow for the `vendor/llama.cpp` + `cpp/rn-*`
   layout).
2. Port `llamaCpp/src/main/cpp/jni.cpp` and the Kotlin-exposed JNI surface to
   the current `rn-llama` / `rn-completion` / `rn-slot*` APIs; add
   `rn-decision.cpp` to the CMake source list (or verify it is globbed).
3. Re-apply/adapt the two patches in `llamaCpp/patches/`.
4. Rebuild all ABI variants with the release NDK/CMake config and publish a new
   Maven Central release.
5. (Optional consumer-side follow-up) `llama_model_load` is now enough to load
   LFM3; the app-side chat-template detector may also need an explicit `lfm3`
   template, but that's separate from this loading failure.

## Acceptance criteria

- A unit/smoke test loads a small LFM3 GGUF through `LlamaContext` and completes
  at least one prompt without `unknown model architecture: 'lfm3'`.
- Existing architectures (`lfm2`, `lfm2moe`, Llama, Qwen, Gemma, etc.) still
  load and generate.
- Existing Kotlin-facing API stays source-compatible for consumers (`0.5.x`
  params/callbacks) or the breaking API change is documented in release notes.

---

## Shorter note if filing as a single comment

> LFM3 GGUFs currently fail in `llamacpp-kotlin 0.5.3` with
> `unknown model architecture: 'lfm3'`. The `0.5.3` AAR has `lfm2`/`lfm2moe` in
> every `.so` but no `lfm3`, and `llamaCpp/src/main/cpp/lib/models/` only has
> `lfm2.cpp`. Upstream `Vali-98/cui-llama.rn` main is already on llama.cpp
> v0.8.0 (commit `47588230`, 2026-10-30) and includes `vendor/llama.cpp/src/models/lfm3.cpp`,
> `lfm3vl.cpp`, and `LLM_ARCH_LFM3` in `llama-arch.cpp`. Could `llamaCpp/src/main/cpp/lib/`
> be re-synced from current `cui-llama.rn` main (and `jni.cpp`/`rn-*` API drift
> fixed) so a new release picks up LFM3? I'm happy to test a patched build.
