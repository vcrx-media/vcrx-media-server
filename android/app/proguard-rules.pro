# Navigation routes and API models are kotlinx.serialization classes. The library
# ships equivalent rules; these keep the app working if they ever change.
-keep,includedescriptorclasses class io.github.pete_builds.vcrx.**$$serializer { *; }
-keepclassmembers class io.github.pete_builds.vcrx.** {
    *** Companion;
}
-keepclasseswithmembers class io.github.pete_builds.vcrx.** {
    kotlinx.serialization.KSerializer serializer(...);
}
