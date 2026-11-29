# Keep manifest-registered components (Android resolves them by name at runtime)
-keep class team159.cc.MainActivity
-keep class team159.cc.DataSyncService
-keep class team159.cc.SyncReceiver

# Keep NativeData JNI bridge: class name + all native method signatures must match the .so
-keepclasseswithmembernames class team159.cc.NativeData {
    native <methods>;
}
-keep class team159.cc.NativeData { *; }

# WorkManager uses Room internally; generated *_Impl classes are loaded via reflection
-keep class androidx.work.impl.WorkDatabase_Impl { *; }
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Database class * { *; }

# WorkManager worker classes need their two-arg constructor for WorkerFactory
-keep public class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}
-keep class * extends androidx.work.Worker
-keep class * extends androidx.work.InputMerger

# OkHttp / Okio reflection internals
-dontwarn okhttp3.**
-dontwarn okio.**
