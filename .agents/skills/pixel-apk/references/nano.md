# One on-device experience

Use the same Compose code for every product that offers a brief. Apps supply the facts, eligible topics, source, links and callbacks. Use English UI. Preserve the user's choice of name and the domain-specific explanation.

## Integrate

1. For a new module pass `--nano` to `scripts/new_app.py` only when requested. This installs the optional runtime. It does not enable inference. For existing apps register `"nano": true` in apps.json, copy `assets/nano/FamilyNanoClient.kt` unchanged to the app's src/main/java, add `com.google.mlkit:genai-prompt:1.0.0` and remove the eager MlKitInitProvider in the manifest as in new_app.py. Retain one client per process. Other apps keep ML Kit out of their build.
2. Pass a persisted, initially false preference to `NanoSettingsRow` and `NanoSettingsPage`. Route both settings and the brief to the same page. Use the shared availability states, consent, privacy copy, terms and explicit download action. Do not check availability before opt-in. Keep the option to hide the brief separate from consent.
3. Show `FamilyBrief` inline on the landing screen. Keep alerts, failed readings and actions in progress above it. Use a stable day and profile key without personal text. A recomposition, a one-minute tick or Back must not start a new reveal. Supply the actual foreground and loading state. Never add another timer, shimmer, animated panel, AI tab or custom badge.
4. Use `rememberBriefTopic` with an ordered list of allowed enum values. The first local fact is the default. Pass only category names to the highlight prompt. All facts, dates and counts come from app code. Reject arbitrary model prose. A selection may change the order of verified facts only. Skip inference for sensitive input, missing facts and safety decisions.
5. For questions use `FamilyAskPage` with local matching first, a nullable prompt for eligible unresolved questions and a lookup returning `BriefAnswer`. The prompt callback must return null for unsupported or sensitive input. Never pass account tokens, alerts or precise positions. Never save questions or enable actions based on answers.
6. Run `check_family.py`, `check_design.py . --release`, `BriefContractTest` and the product gallery. Cover both themes, large text, unavailable and downloading models, reduced motion, power saver, cancellation and a late reply. Verify real AICore separately on supported hardware.

## Shared call pattern

```kotlin
private val engine = ua.olex.family.nano.FamilyNanoClient<Topic>()

// In the landing screen. facts is a LinkedHashMap of verified sentences.
val choices = facts.keys.toList()
val pick = rememberBriefTopic(key, prompt, choices, engine, enabled, visible, pending)
FamilyBrief("Daily brief", facts[pick] ?: fallback, key, pending, visible, source,
    modelPicked = pick != null, onNano = openSettings) {
    Details()
}
```

The gradient uses two lines at 100% and 60% width, a 1/3 phase offset and a one-second rightward pass. The automatic reveal uses the shared 250 ms easing with no rebound. Only an intentional tap uses the expansion spring. The animation clock is independent of model latency. See FamilyBrief.kt, FamilyAskPage.kt, SummaryLines.kt and FamilyMotion.kt in the kit.
