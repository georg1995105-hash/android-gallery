# Библиотеки (Compose, Coil, telephoto, Media3) поставляют собственные consumer-правила.
# Здесь — только правила самого приложения.

# Parcelable-маршруты навигации сохраняются в Bundle.
-keep class io.personal.gallery.ui.nav.** implements android.os.Parcelable { *; }

# ONNX Runtime: нативный код обращается к Java-классам по именам через JNI.
-keep class ai.onnxruntime.** { *; }
