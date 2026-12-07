-optimizationpasses 5
-allowaccessmodification
-repackageclasses 'h'
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(...);
    public static int d(...);
    public static int i(...);
}
-keep class com.hamseda.ApkProvider { *; }
-keep class com.hamseda.AudioService { *; }
-keep class com.hamseda.MainActivity { *; }
-keep class com.hamseda.TorchActivity { *; }
