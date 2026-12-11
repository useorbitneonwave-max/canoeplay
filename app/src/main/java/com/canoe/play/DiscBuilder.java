package com.canoe.play;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * Disc games (PlayStation, Sega CD) usually come as a .cue file plus one or more .bin
 * tracks. Those pieces are uploaded one by one into a waiting area; once a batch is done,
 * each disc is packed into a single .zip game. A lone .bin without a .cue gets a .cue
 * written for it.
 */
public class DiscBuilder {

    private static final Pattern FILE_LINE = Pattern.compile("^\\s*FILE\\s+(?:\"([^\"]+)\"|(\\S+))", Pattern.CASE_INSENSITIVE);
    private static final long STALE = 24L * 60 * 60 * 1000;

    private final File pending;
    private final File games;

    DiscBuilder(File filesDir, File gamesDir) {
        pending = new File(filesDir, "pending-discs");
        //noinspection ResultOfMethodCallIgnored
        pending.mkdirs();
        games = gamesDir;
    }

    static boolean isDiscPart(String name) {
        String e = RomLibrary.ext(name);
        return e.equals("cue") || e.equals("bin") || e.equals("img");
    }

    void addPart(File tmp, String name) throws Exception {
        copy(tmp, new File(pending, name));
    }

    /** Packs every complete disc that's waiting. Returns what happened, for the phone page. */
    synchronized JSONObject finish() {
        JSONArray built = new JSONArray(), waiting = new JSONArray();
        File[] all = pending.listFiles();
        List<File> used = new ArrayList<>();
        if (all != null) {
            // 1. discs that came with a .cue
            for (File cue : all) {
                if (!RomLibrary.ext(cue.getName()).equals("cue")) continue;
                List<String> refs = tracks(cue);
                List<File> parts = new ArrayList<>();
                List<String> missing = new ArrayList<>();
                for (String r : refs) {
                    File f = findIgnoreCase(r);
                    if (f == null) missing.add(r); else parts.add(f);
                }
                if (refs.isEmpty() || !missing.isEmpty()) {
                    waiting.put(cue.getName() + " is waiting for: " + (refs.isEmpty() ? "its tracks" : join(missing)));
                    used.add(cue);
                    used.addAll(parts);
                    continue;
                }
                String stem = RomLibrary.stem(cue.getName());
                try {
                    if (parts.size() == 1) {
                        // one data track: the emulator opens the .bin directly, no unpacking needed
                        moveInto(parts.get(0), stem);
                    } else {
                        pack(stem, cue.getName(), readAll(cue), parts);
                    }
                    built.put(stem);
                    delete(cue);
                    for (File p : parts) if (p.exists()) delete(p);
                } catch (Exception e) {
                    waiting.put(stem + ": couldn't build (" + e.getMessage() + ")");
                }
                used.add(cue);
                used.addAll(parts);
            }
            // 2. single .bin / .img discs without a .cue: write one
            all = pending.listFiles();
            if (all != null) for (File bin : all) {
                String e = RomLibrary.ext(bin.getName());
                if (!(e.equals("bin") || e.equals("img")) || used.contains(bin) || !bin.isFile()) continue;
                if (bin.getName().toLowerCase(Locale.US).contains("(track ")) {
                    waiting.put(bin.getName() + " is one track of a disc; send its .cue file too");
                    continue;
                }
                String stem = RomLibrary.stem(bin.getName());
                try {
                    moveInto(bin, stem);
                    built.put(stem);
                } catch (Exception ex) {
                    waiting.put(stem + ": couldn't build (" + ex.getMessage() + ")");
                }
            }
        }
        cleanStale();
        JSONObject o = new JSONObject();
        try {
            o.put("built", built);
            o.put("waiting", waiting);
        } catch (Exception ignored) {}
        return o;
    }

    /** Puts a single-track disc into the library as a plain .bin file. */
    private void moveInto(File bin, String stem) throws Exception {
        File dest = new File(games, stem + ".bin");
        delete(dest);
        if (!bin.renameTo(dest)) {
            copy(bin, dest);
            delete(bin);
        }
    }

    /**
     * Older versions zipped single-track discs (e.g. Crash Bandicoot), which made the
     * emulator unpack hundreds of MB in memory. Turn those back into plain .bin files.
     */
    void unzipSingleTrackDiscs() {
        File[] all = games.listFiles();
        if (all == null) return;
        for (File z : all) {
            if (!RomLibrary.ext(z.getName()).equals("zip")) continue;
            java.util.zip.ZipFile zip = null;
            try {
                zip = new java.util.zip.ZipFile(z);
                java.util.zip.ZipEntry bin = null;
                int bins = 0, cues = 0, other = 0;
                java.util.Enumeration<? extends java.util.zip.ZipEntry> en = zip.entries();
                while (en.hasMoreElements()) {
                    java.util.zip.ZipEntry e = en.nextElement();
                    if (e.isDirectory()) continue;
                    String x = RomLibrary.ext(e.getName());
                    if (x.equals("bin") || x.equals("img")) { bins++; bin = e; }
                    else if (x.equals("cue")) cues++;
                    else other++;
                }
                if (bins != 1 || cues != 1 || other != 0) continue;
                String stem = RomLibrary.stem(z.getName());
                File tmp = new File(games, "." + stem + ".bin.part");
                InputStream in = zip.getInputStream(bin);
                java.io.OutputStream out = new FileOutputStream(tmp);
                byte[] buf = new byte[256 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                out.close();
                in.close();
                zip.close();
                zip = null;
                if (tmp.renameTo(new File(games, stem + ".bin"))) delete(z);
            } catch (Exception ignored) {
            } finally {
                if (zip != null) try { zip.close(); } catch (Exception ignored) {}
            }
        }
    }

    private void pack(String stem, String cueName, byte[] cue, List<File> parts) throws Exception {
        File tmp = new File(games, "." + stem + ".zip.part");
        ZipOutputStream z = new ZipOutputStream(new FileOutputStream(tmp));
        z.setLevel(Deflater.BEST_SPEED);
        z.putNextEntry(new ZipEntry(cueName));
        z.write(cue);
        z.closeEntry();
        byte[] buf = new byte[256 * 1024];
        for (File p : parts) {
            z.putNextEntry(new ZipEntry(p.getName()));
            InputStream in = new FileInputStream(p);
            int n;
            while ((n = in.read(buf)) > 0) z.write(buf, 0, n);
            in.close();
            z.closeEntry();
        }
        z.close();
        File dest = new File(games, stem + ".zip");
        delete(dest);
        if (!tmp.renameTo(dest)) throw new Exception("couldn't save");
    }

    private static List<String> tracks(File cue) {
        List<String> out = new ArrayList<>();
        try {
            BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(cue), "ISO-8859-1"));
            String line;
            while ((line = r.readLine()) != null) {
                Matcher m = FILE_LINE.matcher(line);
                if (m.find()) {
                    String f = m.group(1) != null ? m.group(1) : m.group(2);
                    f = new File(f.replace('\\', '/')).getName();
                    if (!out.contains(f)) out.add(f);
                }
            }
            r.close();
        } catch (Exception ignored) {}
        return out;
    }

    private File findIgnoreCase(String name) {
        File exact = new File(pending, name);
        if (exact.isFile()) return exact;
        File[] all = pending.listFiles();
        if (all != null) for (File f : all) if (f.getName().equalsIgnoreCase(name)) return f;
        return null;
    }

    private static boolean isSegaCd(File bin) {
        try {
            InputStream in = new FileInputStream(bin);
            byte[] b = new byte[64];
            int n = in.read(b);
            in.close();
            String s = new String(b, 0, Math.max(0, n), Charset.forName("ISO-8859-1"));
            return s.contains("SEGADISCSYSTEM") || s.contains("SEGA SEGASYSTEM");
        } catch (Exception e) {
            return false;
        }
    }

    /** Pieces that never got their partners are removed after a day. */
    private void cleanStale() {
        File[] all = pending.listFiles();
        if (all == null) return;
        for (File f : all) if (System.currentTimeMillis() - f.lastModified() > STALE) delete(f);
    }

    private static byte[] readAll(File f) throws Exception {
        InputStream in = new FileInputStream(f);
        byte[] b = new byte[(int) f.length()];
        int n = 0, r;
        while (n < b.length && (r = in.read(b, n, b.length - n)) > 0) n += r;
        in.close();
        return b;
    }

    private static String join(List<String> l) {
        StringBuilder sb = new StringBuilder();
        for (String s : l) { if (sb.length() > 0) sb.append(", "); sb.append(s); }
        return sb.toString();
    }

    private static void delete(File f) {
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    private static void copy(File src, File dst) throws Exception {
        InputStream in = new FileInputStream(src);
        java.io.OutputStream out = new FileOutputStream(dst);
        try {
            byte[] buf = new byte[256 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } finally {
            in.close();
            out.close();
        }
    }
}
