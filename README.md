# VideoCutEditorAndroid

[![JitPack](https://jitpack.io/v/noho501/VideoCutEditorAndroid.svg)](https://jitpack.io/#noho501/VideoCutEditorAndroid)

Android Kotlin library (`:videocuteditor`) + Demo app (`:app`) with XML + Data Binding and 100% feature parity with iOS `VideoCutEditor`.

## Features

- Interactive horizontal thumbnail timeline with lazy decoding, pinch-to-zoom (`6..96 dp/s`), centered playhead, and time bubble (`MM:SS.d`).
- Inline start/end handle trimming (`>= 3s` minimum cut duration), tap-to-select, and dimmed gaps outside cuts.
- 7 visual transitions (`None`, `Fade`, `Slide`, `Zoom`, `Wipe`, `Cube`, `Glitch`) with configurable duration (`0.1s..2.0s`) and audio crossfade.
- Optional, independent **Intro & Outro** title clips with 6 native templates (`Sports Dynamic`, `Minimal`, `Broadcast`, `Championship`, `Energy`, `Retro`), 12 entrance/exit animations, logo/background/theme/typography customization, optional audio with fade-in/fade-out, real-time preview, and offline cached MP4 encoding.
- Instant render-free full-screen preview via synchronized Media3 `ExoPlayer` tracks plus zero-decoder `VideoBookendRenderer` Intro/Outro rendering with preview session caching.
- Cuts list supporting tap selection, swipe-left to reveal Delete (tap Delete to confirm; swipe right or tap row to dismiss), and long-press drag reordering.
- Single-pass MP4 export via Media3 `Transformer` with disk-space check, progress reporting, cancellation, and Gallery saving (`MediaStore`).
- Adaptive compact portrait & wide landscape (`w700dp-land`) layouts with seamless playback continuity across screen rotation on all editor/preview screens and full Android 15/16 edge-to-edge support (`compileSdk = 36`, `minSdk = 28`).
- Built-in localization for **21 languages** — English, Vietnamese, and 19 additional languages (`ar`, `cs`, `de`, `es`, `fr`, `hi`, `id`, `it`, `ja`, `ko`, `ms`, `pl`, `pt-rBR`, `ru`, `sk`, `th`, `tr`, `uk`, `zh-rCN`) — with clean resource grouping.

## Requirements

- Android API 28+ (`minSdk = 28`)
- `compileSdk = 36`
- Java 17

## Installation (JitPack)

1. Add JitPack to `settings.gradle.kts`:

```kotlin
dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        maven { url = uri("https://jitpack.io") }
    }
}
```

2. Add the dependency in your app module `build.gradle.kts`:

```kotlin
dependencies {
    implementation("com.github.noho501:VideoCutEditorAndroid:1.1")
}
```

## Public API Usage

### Launch the Editor UI

```kotlin
import android.net.Uri
import com.github.noho501.videocuteditor.model.VideoCut
import com.github.noho501.videocuteditor.ui.VideoCutEditorContract
import com.github.noho501.videocuteditor.ui.VideoCutEditorInput

private val editorLauncher = registerForActivityResult(VideoCutEditorContract()) { outputFile ->
    outputFile?.let { file ->
        // Exported MP4 file inside <cacheDir>/VideoCutEditor/<UUID>.mp4
    }
}

fun openEditor(
    videoUri: Uri,
    cuts: List<VideoCut>,
    autoSaveToGallery: Boolean = true,
) {
    editorLauncher.launch(
        VideoCutEditorInput(
            videoUri = videoUri,
            cuts = cuts,
            autoSaveToGallery = autoSaveToGallery,
        )
    )
}
```

Set `autoSaveToGallery = false` if the host app wants to handle saving the exported MP4 itself (for example via `ActivityResultContracts.CreateDocument`) — the editor skips `MediaStore` Gallery saving and the `"Saved"` dialog, returning the temporary exported file immediately.

### Headless Export & File Cleanup

```kotlin
import com.github.noho501.videocuteditor.export.VideoCutExporter
import com.github.noho501.videocuteditor.model.VideoTransition
import com.github.noho501.videocuteditor.model.VideoTransitionSettings
import com.github.noho501.videocuteditor.storage.VideoCutFileManager

val outputFile = VideoCutFileManager.makeOutputFile(context)
val exporter = VideoCutExporter(context)
exporter.export(
    sourceUri = videoUri,
    cuts = cuts,
    transitionSettings = VideoTransitionSettings.create(VideoTransition.FADE, 0.5),
    outputFile = outputFile,
    onProgress = { progress -> /* 0f..1f */ },
    onComplete = { result -> /* Result<File> */ }
)

// Cancel an in-progress export if needed
exporter.cancel()

// Release resources when the exporter is no longer needed
exporter.release()

// Clean up temporary exported files
VideoCutFileManager.remove(context, outputFile)
VideoCutFileManager.clearTemporaryFiles(context)
```

### Intro and Outro

Intro and Outro are independent optional title clips rendered by a shared deterministic `VideoBookendRenderer` engine for both preview and offline MP4 export. Their timeline controls and list cards stay outside highlight numbering and drag reordering, and removing a title clip never alters source cut timestamps.

```kotlin
import com.github.noho501.videocuteditor.model.VideoBookendConfiguration
import com.github.noho501.videocuteditor.model.VideoBookendTemplate
import com.github.noho501.videocuteditor.ui.VideoCutEditorInput
import com.github.noho501.videocuteditor.ui.VideoCutEditorResultContract

private val editorLauncher = registerForActivityResult(
    VideoCutEditorResultContract(this)
) { result ->
    val exportedFile = result?.outputFile
    val updatedIntro = result?.intro // null if removed or unconfigured
    val updatedOutro = result?.outro
}

fun openEditorWithBookends(videoUri: Uri, cuts: List<VideoCut>) {
    val intro = VideoBookendConfiguration(template = VideoBookendTemplate.CHAMPIONSHIP).let {
        it.copy(
            duration = 3.0,
            title = it.title.copy(text = "Season highlights"),
            subtitle = it.subtitle.copy(text = "The final"),
        )
    }

    val input = VideoCutEditorInput.create(
        context = this,
        videoUri = videoUri,
        cuts = cuts,
        introEnabled = true,
        outroEnabled = true,
        initialIntro = intro,
        initialOutro = null,
        useSavedPreferencesWhenNull = true, // Set false to force null instead of restoring saved preference
    )
    editorLauncher.launch(input)
}
```

By default (`useSavedPreferencesWhenNull = true`), `VideoCutEditorActivity` restores the most recently saved Intro/Outro when `initialIntro` or `initialOutro` is `null`. Pass `useSavedPreferencesWhenNull = false` if the host app wants full explicit control (including starting with `null`).

Headless export also accepts optional `intro` and `outro` configurations:

```kotlin
exporter.export(
    sourceUri = videoUri,
    cuts = cuts,
    transitionSettings = VideoTransitionSettings.create(VideoTransition.FADE, 0.5),
    intro = intro,
    outro = outro,
    outputFile = outputFile,
    onProgress = { progress -> /* 0f..1f */ },
    onComplete = { result -> /* Result<File> */ }
)

// Release cached bookend temporary files when the exporter is no longer needed
exporter.release()
```

The final composition order is `Intro → Cut 1 → [Transition] → Cut 2 → … → Outro`, with hard cuts at Intro/Outro boundaries so each title clip's own entrance/exit animation controls its opening and closing.

## Versioning

Releases follow a 2-part `MAJOR.MINOR` version format (starting from `1.0`, e.g. `1.0`, `1.1`, `2.0`), managed centrally via `VERSION_NAME` in `gradle.properties`. The `:app` demo module derives `versionCode` automatically as `MAJOR * 100 + MINOR` (`1.0` -> `100`).

## Localization

`:videocuteditor` bundles complete localization for **21 languages**: **English** (`res/values/strings.xml`), **Vietnamese** (`res/values-vi/strings.xml`), and **19 additional languages** (`ar`, `cs`, `de`, `es`, `fr`, `hi`, `id`, `it`, `ja`, `ko`, `ms`, `pl`, `pt-rBR`, `ru`, `sk`, `th`, `tr`, `uk`, `zh-rCN`), organized by feature section (`Common`, `Main Editor`, `Transitions & Shared Effects`, `Alerts & Errors`, and `Intro & Outro`). Strings automatically follow the device/app locale (including `AppCompatDelegate.setApplicationLocales(...)`), and host apps can override any `vce_*` string key in their own `strings.xml`.
