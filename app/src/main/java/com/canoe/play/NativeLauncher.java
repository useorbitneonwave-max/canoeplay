package com.canoe.play;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Environment;
import android.provider.Settings;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Hands big disc games (PlayStation, Sega CD) to the RetroArch app, which runs natively
 * on the device instead of inside the browser view. Those games are kept in a shared
 * folder, /CanoePlay/PS1 and /CanoePlay/Sega CD, so RetroArch can open them.
 */
public class NativeLauncher {

    /** RetroArch editions on the Play Store, best first. */
    static final String[] PACKAGES = {"com.retroarch.aarch64", "com.retroarch", "com.retroarch.ra32"};
    static final String ACTIVITY = "com.retroarch.browser.retroactivity.RetroActivityFuture";

    static boolean handles(String core) {
        return "psx".equals(core) || "segaCD".equals(core);
    }

    static String coreFile(String core) {
        return "psx".equals(core) ? "pcsx_rearmed_libretro_android.so" : "genesis_plus_gx_libretro_android.so";
    }

    static String folderFor(String core) {
        return "psx".equals(core) ? "PS1" : "Sega CD";
    }

    static File sharedRoot() {
        return new File(Environment.getExternalStorageDirectory(), "CanoePlay");
    }

    static String installedPackage(Context c) {
        PackageManager pm = c.getPackageManager();
        for (String p : PACKAGES) {
            try {
                pm.getPackageInfo(p, 0);
                return p;
            } catch (PackageManager.NameNotFoundException ignored) {}
        }
        return null;
    }

    static boolean inShared(File f) {
        try {
            return f.getCanonicalPath().startsWith(sharedRoot().getCanonicalPath() + File.separator);
        } catch (Exception e) {
            return false;
        }
    }

    /** Starts the game in RetroArch. Returns "ok" or a reason code for the library page. */
    static String launch(final Activity a, File rom, String core) {
        final String pkg = installedPackage(a);
        if (pkg == null) return "no-retroarch";
        if (rom == null || !rom.isFile()) return "not-found";
        if (!inShared(rom)) return "needs-storage";

        final Intent i = new Intent(Intent.ACTION_MAIN);
        i.setClassName(pkg, ACTIVITY);
        i.putExtra("ROM", rom.getAbsolutePath());
        i.putExtra("LIBRETRO", "/data/data/" + pkg + "/cores/" + coreFile(core));
        i.putExtra("CONFIGFILE", Environment.getExternalStorageDirectory().getAbsolutePath()
                + "/Android/data/" + pkg + "/files/retroarch.cfg");
        String ime = Settings.Secure.getString(a.getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
        if (ime != null) i.putExtra("IME", ime);
        i.putExtra("DATADIR", "/data/data/" + pkg);
        i.putExtra("QUITFOCUS", "");
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_NO_HISTORY);
        a.runOnUiThread(new Runnable() {
            @Override public void run() {
                try { a.startActivity(i); } catch (Exception ignored) {}
            }
        });
        return "ok";
    }

    /** Opens RetroArch's Play Store page. */
    static void openStore(final Activity a) {
        a.runOnUiThread(new Runnable() {
            @Override public void run() {
                try {
                    a.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=com.retroarch.aarch64"))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                } catch (Exception e) {
                    try {
                        a.startActivity(new Intent(Intent.ACTION_VIEW,
                                Uri.parse("https://play.google.com/store/apps/details?id=com.retroarch.aarch64"))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
                    } catch (Exception ignored) {}
                }
            }
        });
    }

    /** Opens RetroArch itself (for the one-time core download). */
    static void openRetroArch(final Activity a) {
        final String pkg = installedPackage(a);
        if (pkg == null) { openStore(a); return; }
        a.runOnUiThread(new Runnable() {
            @Override public void run() {
                Intent i = a.getPackageManager().getLeanbackLaunchIntentForPackage(pkg);
                if (i == null) i = a.getPackageManager().getLaunchIntentForPackage(pkg);
                if (i != null) try { a.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Exception ignored) {}
            }
        });
    }

    /**
     * Moves PlayStation / Sega CD games out of CanoePlay's private storage into the shared
     * folder. Single files are moved; disc zips are unpacked into a folder of their own
     * (.cue + .bin tracks). BIOS files are copied to /CanoePlay/BIOS for RetroArch.
     * Returns true if anything changed.
     */
    static synchronized boolean moveToShared(File gamesDir, File biosRoot) {
        File root = sharedRoot();
        if (!root.isDirectory() && !root.mkdirs()) return false; // no storage permission yet
        boolean changed = false;
        File[] all = gamesDir.listFiles();
        if (all != null) for (File f : all) {
            if (!f.isFile() || f.getName().startsWith(".")) continue;
            RomLibrary.Sys s = RomLibrary.detect(f);
            if (s == null || !handles(s.core)) continue;
            File dir = new File(root, folderFor(s.core));
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
            try {
                if (RomLibrary.ext(f.getName()).equals("zip")) {
                    File gameDir = new File(dir, RomLibrary.stem(f.getName()));
                    //noinspection ResultOfMethodCallIgnored
                    gameDir.mkdirs();
                    unzip(f, gameDir);
                } else {
                    copy(f, new File(dir, f.getName()));
                }
                //noinspection ResultOfMethodCallIgnored
                f.delete();
                changed = true;
            } catch (Exception ignored) {}
        }
        // BIOS files, so RetroArch can use them (set its System/BIOS folder to /CanoePlay/BIOS)
        File bios = new File(root, "BIOS");
        File[] systems = biosRoot.listFiles();
        if (systems != null) for (File sys : systems) {
            File[] files = sys.listFiles();
            if (files == null) continue;
            for (File b : files) {
                File dest = new File(bios, b.getName());
                if (dest.isFile() && dest.length() == b.length()) continue;
                //noinspection ResultOfMethodCallIgnored
                bios.mkdirs();
                try { copy(b, dest); } catch (Exception ignored) {}
            }
        }
        return changed;
    }

    private static void unzip(File zip, File dir) throws Exception {
        ZipFile z = new ZipFile(zip);
        try {
            Enumeration<? extends ZipEntry> en = z.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                if (e.isDirectory()) continue;
                String name = new File(e.getName()).getName();
                if (name.isEmpty() || name.startsWith(".")) continue;
                InputStream in = z.getInputStream(e);
                write(in, new File(dir, name));
            }
        } finally {
            z.close();
        }
    }

    private static void copy(File src, File dst) throws Exception {
        if (src.renameTo(dst)) return;
        write(new FileInputStream(src), dst);
    }

    private static void write(InputStream in, File dst) throws Exception {
        File tmp = new File(dst.getPath() + ".part");
        OutputStream out = new FileOutputStream(tmp);
        try {
            byte[] buf = new byte[256 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } finally {
            in.close();
            out.close();
        }
        //noinspection ResultOfMethodCallIgnored
        dst.delete();
        if (!tmp.renameTo(dst)) throw new Exception("couldn't save " + dst.getName());
    }
}
