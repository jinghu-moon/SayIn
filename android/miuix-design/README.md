# Miuix design library

This Android library maps Yue neutral and feedback colors to Miuix color
roles. The application supplies the brand color and its foreground. The
theme follows system dark mode by default, or accepts an explicit `dark`
value. Components live in `seeyuer.miuix.component` and can run under any
`MiuixTheme`.

```kotlin
import androidx.compose.ui.graphics.Color
import seeyuer.miuix.theme.NeutralMiuixTheme

NeutralMiuixTheme(brand = Color(0xFF1F75DB)) {
    AppContent()
}
```

`SegmentedControl` combines a segmented selector with spring-based horizontal
page transitions. `SegmentSelector` and `SegmentedPageContent` can also be
placed in separate layouts. Optional icons use Compose `ImageVector`.
`AnimatedCheckMark` draws an animated check stroke. Attach click handling and
selection semantics to the row or other control that owns the selection.

`InAppToast.kt` provides a themed, in-window notification stack. Keep one
`rememberToastHostState()` per window, provide it through `LocalToastHostState`,
and place `ToastHost` above the content with the window's actual insets and
control clearance. `show` returns the displayed ID, which can be used to
update a loading message in place or dismiss it.

`seeyuer.miuix.foundation.shape.SmoothCapsuleShape` is a Compose `Shape` for
horizontal capsules. Use `CapsuleShapes.Compact`, `Standard`, or `Long` for
26°, 30°, or 38° maximum shoulder angles. The shape preserves at least a
quarter of the standard capsule's straight edge. Heights below 24 dp
use standard rounded corners by default. `SegmentSelector` uses the same angle
for both layers and offsets the indicator so its outer cap matches the track
at either end of the selector.

The [smooth capsule design document](../../docs/101-android-smooth-capsule.md)
covers the geometry, fitting algorithm, alternatives, and verification.

To use the directory as a source module in another Gradle project, include
`:miuix-design` in its settings and add `implementation(project(":miuix-design"))`
to the app. Use the plugin and library aliases in the module's build file
with the consuming project's version catalog.

For an AAR, run `scripts/gradle.ps1 :miuix-design:assembleRelease` from this
repository. The output is `build/outputs/aar/miuix-design-release.aar` under
this module. A direct AAR dependency also needs Compose UI, Compose
Foundation, Compose Animation and Miuix UI in the consuming application. The current build
uses Compose BOM `2026.09.00`, Miuix `0.9.5-rc04` and compile SDK 37.2.
The minimum Android version is API 31.

Use the default Miuix button and switch colors to inherit the theme.
Miuix `Button` uses `secondaryVariant` and `onSecondaryVariant`.
`Switch` and `SwitchPreference` use `secondary` and `onSecondary` for
their unchecked track and thumb.
