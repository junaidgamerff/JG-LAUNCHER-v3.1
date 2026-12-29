package net.kdt.pojavlaunch.plugins;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.util.Log;

import java.io.File;

public class FFmpegPlugin {
    public static boolean isAvailable = false;
    public static String libraryPath;
    public static String executablePath;
    public static synchronized void discover(Context context) {
        isAvailable = false;
        libraryPath = null;
        executablePath = null;
        PackageManager manager = context.getPackageManager();
        try {
            PackageInfo ffmpegPluginInfo = manager.getPackageInfo("net.kdt.pojavlaunch.ffmpeg", 0);
            if (ffmpegPluginInfo.applicationInfo == null
                    || ffmpegPluginInfo.applicationInfo.nativeLibraryDir == null) {
                Log.w("FFmpegPlugin", "FFmpeg plugin has no native library directory");
                return;
            }
            File ffmpegExecutable = new File(ffmpegPluginInfo.applicationInfo.nativeLibraryDir, "libffmpeg.so");
            if (!ffmpegExecutable.isFile() || !ffmpegExecutable.canRead()) {
                Log.w("FFmpegPlugin", "FFmpeg plugin does not contain a readable libffmpeg.so for this device ABI");
                return;
            }

            libraryPath = ffmpegExecutable.getParentFile().getCanonicalPath();
            executablePath = new File(libraryPath, ffmpegExecutable.getName()).getCanonicalPath();
            isAvailable = true;
        } catch (PackageManager.NameNotFoundException e) {
            Log.i("FFmpegPlugin", "Optional FFmpeg plugin is not installed");
        } catch (Exception e) {
            Log.w("FFmpegPlugin", "Failed to discover a compatible FFmpeg plugin", e);
        }
    }
}
