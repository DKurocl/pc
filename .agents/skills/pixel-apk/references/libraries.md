# Runtime libraries

Policy pins below are selected versions (inferred decisions). Platform APIs use the generated app's SDK contract: min 35, compile 37.1. Do not add a dependency for a platform feature.

| Need | One implementation | Reason |
| --- | --- | --- |
| HTTP | Platform HttpsURLConnection | TLS and caching without another client pool. |
| JSON | Platform android.util.JsonReader / JsonWriter | Streaming, explicit fields, no reflective adapters. |
| Images | Platform ImageDecoder with setTargetSize | Downsample to measured slot dimensions before allocation. |
| Local relational data | Platform SQLiteOpenHelper | Transactions without a second persistence layer. |
| Settings | Platform SharedPreferences | Small private preferences; batch edits off critical startup. |
| Deferrable background work | Platform JobScheduler | System batching, constraints and cancellation. |
| Dates | Platform java.time | Locale and time-zone support. |
| Widgets | Platform AppWidgetProvider and RemoteViews | Updates driven by system or data events. |
| Tiles | Platform TileService | Bind on demand. |
| Bundled maps | Compose Canvas, BOM 2026.09.00 | Draw offline geometry; no map engine or network. |

Do not add reflection-heavy JSON, a DI framework for a single app module, duplicate HTTP or image stacks, analytics, crash SDKs, or launch-time threads and wakeups. Record a justified exception as a line in apps/<slug>/DECISIONS.md: Library: group:name:version | need and why the permitted choice is insufficient. The resolved Gradle check compares direct runtime dependencies, including those in shared project modules, against the checked-in allowlist. Test tools have a separate classpath.
