package com.canoe.play;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * BIOS files the user adds from their own consoles. Each file is recognised by its
 * standard name, kept per system, and handed to the emulator when a game starts.
 */
public class BiosStore {

    /** One system's BIOS needs. "files" are alternatives unless allNeeded is true. */
    static class Entry {
        final String core, system;
        final String[] files;
        final boolean required, allNeeded;
        final String note;
        Entry(String core, String system, String[] files, boolean required, boolean allNeeded, String note) {
            this.core = core; this.system = system; this.files = files;
            this.required = required; this.allNeeded = allNeeded; this.note = note;
        }
    }

    static final Entry[] ENTRIES = {
        new Entry("psx", "PlayStation", new String[]{"scph5501.bin", "scph1001.bin", "scph7001.bin", "scph5500.bin", "scph5502.bin"},
                false, false, "Optional. Improves compatibility; any one of these works."),
        new Entry("lynx", "Atari Lynx", new String[]{"lynxboot.img"},
                true, false, "Required. Lynx games won't start without it."),
        new Entry("gba", "Game Boy Advance", new String[]{"gba_bios.bin"},
                false, false, "Optional. Shows the real boot screen; a few games need it."),
        new Entry("nds", "Nintendo DS", new String[]{"bios7.bin", "bios9.bin", "firmware.bin"},
                false, true, "Optional. Add all three together; helps some games."),
        new Entry("segaCD", "Sega CD", new String[]{"bios_CD_U.bin", "bios_CD_E.bin", "bios_CD_J.bin"},
                true, false, "Required. Sega CD games won't start without it (U = USA, E = Europe, J = Japan)."),
    };

    private final File root;
    private final File legacy; // where 1.0.16 kept the PlayStation BIOS

    BiosStore(File filesDir) {
        root = new File(filesDir, "bios2");
        //noinspection ResultOfMethodCallIgnored
        root.mkdirs();
        legacy = new File(filesDir, "bios");
        migrate();
    }

    /** The system and proper file name for a BIOS file, or null if it isn't one. */
    static String[] identify(String fileName) {
        String n = fileName.toLowerCase(Locale.US);
        for (Entry e : ENTRIES) {
            for (String f : e.files) if (f.toLowerCase(Locale.US).equals(n)) return new String[]{e.core, f};
        }
        if (n.matches("scph[-_]?\\d+[a-z]?\\.bin")) return new String[]{"psx", n};
        return null;
    }

    static boolean isBios(String fileName) {
        return identify(fileName) != null;
    }

    /** Saves an uploaded BIOS file under its proper name. Returns the system name. */
    String save(File src, String fileName) throws Exception {
        String[] id = identify(fileName);
        if (id == null) throw new Exception("Not a known BIOS file name");
        File dir = new File(root, id[0]);
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        copy(src, new File(dir, id[1]));
        for (Entry e : ENTRIES) if (e.core.equals(id[0])) return e.system;
        return id[0];
    }

    private List<File> installed(Entry e) {
        List<File> out = new ArrayList<>();
        File dir = new File(root, e.core);
        for (String f : e.files) {
            File x = new File(dir, f);
            if (x.isFile() && x.length() > 0) out.add(x);
        }
        if (e.core.equals("psx")) { // any scph*.bin counts
            File[] all = dir.listFiles();
            if (all != null) for (File x : all) {
                if (!out.contains(x) && identify(x.getName()) != null) out.add(x);
            }
        }
        return out;
    }

    private Entry entry(String core) {
        for (Entry e : ENTRIES) if (e.core.equals(core)) return e;
        return null;
    }

    /**
     * Address the emulator should load the BIOS from for this system, or null.
     * One file is served under its own name; several (DS) are served as one zip.
     */
    String urlFor(String core) {
        Entry e = entry(core);
        if (e == null) return null;
        List<File> have = installed(e);
        if (have.isEmpty()) return null;
        if (e.allNeeded) {
            if (have.size() < e.files.length) return null;
            return "/api/bios/" + core + "/bios.zip";
        }
        return "/api/bios/" + core + "/" + have.get(0).getName();
    }

    /** Bytes or a file for /api/bios/<core>/<name>. */
    Object serve(String core, String name) throws Exception {
        Entry e = entry(core);
        if (e == null) return null;
        if (name.equals("bios.zip")) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            ZipOutputStream z = new ZipOutputStream(b);
            for (File f : installed(e)) {
                z.putNextEntry(new ZipEntry(f.getName()));
                InputStream in = new FileInputStream(f);
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) z.write(buf, 0, n);
                in.close();
                z.closeEntry();
            }
            z.close();
            return b.toByteArray();
        }
        if (name.contains("/") || name.contains("..")) return null;
        File f = new File(new File(root, core), name);
        return f.isFile() ? f : null;
    }

    JSONArray status() {
        JSONArray arr = new JSONArray();
        for (Entry e : ENTRIES) {
            try {
                List<File> have = installed(e);
                JSONObject o = new JSONObject();
                o.put("core", e.core);
                o.put("system", e.system);
                o.put("required", e.required);
                o.put("note", e.note);
                JSONArray files = new JSONArray();
                for (String f : e.files) files.put(f);
                o.put("files", files);
                JSONArray got = new JSONArray();
                for (File f : have) got.put(f.getName());
                o.put("installed", got);
                o.put("ready", e.allNeeded ? have.size() >= e.files.length : !have.isEmpty());
                arr.put(o);
            } catch (Exception ignored) {}
        }
        return arr;
    }

    private void migrate() {
        File[] old = legacy.listFiles();
        if (old == null) return;
        File dir = new File(root, "psx");
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        for (File f : old) {
            if (identify(f.getName()) == null) continue;
            File dest = new File(dir, f.getName());
            if (!dest.exists()) try { copy(f, dest); } catch (Exception ignored) {}
        }
    }

    private static void copy(File src, File dst) throws Exception {
        InputStream in = new FileInputStream(src);
        OutputStream out = new FileOutputStream(dst);
        try {
            byte[] buf = new byte[64 * 1024];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        } finally {
            in.close();
            out.close();
        }
    }
}
