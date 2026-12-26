# LSPosed module
-keep class com.ghostlocation.lsposed.** { *; }
-keep class de.robv.android.xposed.** { *; }

# Keep XposedInit
-keep class com.ghostlocation.lsposed.HookEntry { *; }

# Suppress R8 missing class warning
-dontwarn java.lang.invoke.StringConcatFactory
