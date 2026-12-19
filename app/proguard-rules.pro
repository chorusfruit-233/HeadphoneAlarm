# Shizuku starts these services by class name in a separate process.
-keep class com.headphonealarm.keepalive.AlarmWatchdog { public <init>(); }
-keep class com.headphonealarm.keepalive.BatteryExemptionService { public <init>(); }

# Preferences persist these enum names and read them across app upgrades.
-keepclassmembers enum com.headphonealarm.data.** { public static **[] values(); public static ** valueOf(java.lang.String); }
-keepclassmembers enum com.materialkolor.PaletteStyle { *; }
-keepclassmembers enum com.materialkolor.dynamiccolor.ColorSpec$SpecVersion { *; }
