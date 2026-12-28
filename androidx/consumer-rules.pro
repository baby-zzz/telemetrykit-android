# Screen views are named after the resumed Activity's simple class name (TelemetryAndroid, activityViews), so keep the
# names of Activities readable in minified builds (names only; nothing is kept from being shrunk).
-keepnames class * extends android.app.Activity

# Session replay reads three things of Compose by reflection, because they have no public API (ComposePainters,
# ComposeBackgrounds). R8 sees no use of them and removes them; each rule applies only to classes the app already has.
# r8check/ runs the capture in a minified app: extend it with every new reflective read.
# - the name of an icon's vector (`Filled.Settings`), from which the icon key comes
-keepclassmembers class androidx.compose.ui.graphics.vector.VectorPainter {
    java.lang.String getName*();
}
# - all fields of Modifier.background: the element is recognised by their types, and `brush` goes when an app never sets it
-keepclassmembers class androidx.compose.foundation.BackgroundElement {
    <fields>;
}
# - the package of Material 3's draw lambdas (top app bar, drawer scrim), by which they are told from the app's own
-keeppackagenames androidx.compose.material3
