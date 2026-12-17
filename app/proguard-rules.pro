# Chaquopy resolves its Java bridge by name.
-keep class com.chaquo.python.** { *; }
-keep class dev.volumen.ytdlp.YtDlpEventBridge { *; }
-keep class dev.volumen.ytdlp.YtDlpCancellation { *; }
-keepattributes RuntimeVisibleAnnotations,AnnotationDefault
