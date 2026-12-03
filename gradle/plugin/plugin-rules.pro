# Host dependencies remain library inputs; optimize only this extension.
# Keep the stable entry point while removing release-only debug metadata calls.
-dontobfuscate
-keepattributes *Annotation*,InnerClasses,EnclosingMethod,Signature,LineNumberTable,SourceFile
-keep class com.github.tvbox.osc.mobile.ext.*.PluginEntry { public <init>(); public *; }
-assumenosideeffects class androidx.compose.runtime.ComposerKt {
    public static void sourceInformation(androidx.compose.runtime.Composer, java.lang.String);
    public static void sourceInformationMarkerStart(androidx.compose.runtime.Composer, int, java.lang.String);
    public static void sourceInformationMarkerEnd(androidx.compose.runtime.Composer);
}
