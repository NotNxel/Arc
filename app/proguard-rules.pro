# The accessibility service is referenced from the manifest only; AGP keeps manifest
# components automatically. Nothing in ARC uses reflection, so no extra rules are needed.

# Keep readable stack traces for sideloaded builds.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
