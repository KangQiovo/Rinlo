# Preserve the complete AOSP fallback, including the deliberately live finalizer
# and volatile accesses. Do not add allowoptimization to these keep rules.
-keep class io.github.kangqiovo.rinlo.compat.ReachabilityFence { *; }
-keep class io.github.kangqiovo.rinlo.compat.ReachabilityFence$* { *; }
