# Keep manifest components explicitly safe under aggressive R8 optimization
-keep class dev.edgevolume.app.MainActivity { *; }
-keep class dev.edgevolume.app.QuickVolumeActivity { *; }
-keep class dev.edgevolume.app.OverlayService { *; }
-keep class dev.edgevolume.app.VolumeTileService { *; }
-keep class dev.edgevolume.app.BootReceiver { *; }
-keep class dev.edgevolume.app.ApkFileProvider { *; }
-dontwarn kotlin.**
