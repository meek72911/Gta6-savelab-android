package dev.savelab.android;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.net.Uri;
import android.provider.OpenableColumns;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.zip.ZipFile;

final class SaveLibrary extends SQLiteOpenHelper {
    static final int EDITED = 0;
    static final int ENCRYPTED = 1;
    static final int RETURNED = 2;
    private static final long MAX_IMPORT = 600L * 1024 * 1024;
    private final Context context;

    static final class Backup {
        final File archive;
        final String hash;
        final long date;
        final int containers;
        final String title;
        final String ownerHash;

        Backup(File archive, String hash, long date, int containers, String title, String ownerHash) {
            this.archive = archive;
            this.hash = hash;
            this.date = date;
            this.containers = containers;
            this.title = title;
            this.ownerHash = ownerHash;
        }

        String folder() {
            return archive.getParentFile().getName();
        }
    }

    static final class Imported {
        final File archive;
        final String name;
        final String hash;
        final long sequence;
        final String encryptedSource;

        Imported(File archive, String name, String hash, long sequence, String encryptedSource) {
            this.archive = archive;
            this.name = name;
            this.hash = hash;
            this.sequence = sequence;
            this.encryptedSource = encryptedSource;
        }
    }

    SaveLibrary(Context context) {
        super(context, "savelab_library.db", null, 2);
        this.context = context.getApplicationContext();
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE backups (folder TEXT PRIMARY KEY, hash TEXT NOT NULL, "
                + "received INTEGER NOT NULL, file_size INTEGER NOT NULL, file_modified INTEGER NOT NULL, "
                + "title_id TEXT NOT NULL DEFAULT 'PPSA01547', owner_hash TEXT NOT NULL DEFAULT '')");
        db.execSQL("CREATE TABLE containers (folder TEXT NOT NULL, name TEXT NOT NULL, "
                + "bytes INTEGER NOT NULL, hash TEXT NOT NULL, PRIMARY KEY (folder, name))");
        db.execSQL("CREATE TABLE imports (id INTEGER PRIMARY KEY AUTOINCREMENT, role INTEGER NOT NULL, "
                + "file TEXT NOT NULL UNIQUE, label TEXT NOT NULL, hash TEXT NOT NULL, draft_id INTEGER, "
                + "encrypted_source TEXT NOT NULL DEFAULT '' )");
        createDrafts(db);
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion != 1 || newVersion != 2) {
            throw new IllegalStateException("No SaveLab database migration for this version.");
        }
        db.execSQL("ALTER TABLE backups ADD COLUMN title_id TEXT NOT NULL DEFAULT 'PPSA01547'");
        db.execSQL("ALTER TABLE backups ADD COLUMN owner_hash TEXT NOT NULL DEFAULT ''");
        db.execSQL("ALTER TABLE imports ADD COLUMN draft_id INTEGER");
        db.execSQL("ALTER TABLE imports ADD COLUMN encrypted_source TEXT NOT NULL DEFAULT ''");
        createDrafts(db);
    }

    private void createDrafts(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE drafts (id INTEGER PRIMARY KEY AUTOINCREMENT, folder TEXT NOT NULL, "
                + "created INTEGER NOT NULL)");
        db.execSQL("CREATE INDEX draft_imports ON imports (draft_id, role, id)");
    }

    List<Backup> backups() throws IOException {
        File root = new File(context.getFilesDir(), "backups");
        SQLiteDatabase db = getWritableDatabase();
        File[] folders = root.listFiles(file -> file.isDirectory()
                && file.getName().matches("(GTA-VI|PPSA[0-9]{5})-[0-9]+-[0-9a-f-]{36}"));
        if (folders != null) {
            for (File folder : folders) {
                try {
                    indexBackup(db, folder);
                } catch (IOException | android.database.sqlite.SQLiteException invalid) {
                    // Preserve the files and exclude this entry without hiding other backups.
                    db.delete("containers", "folder=?", new String[]{folder.getName()});
                    db.delete("backups", "folder=?", new String[]{folder.getName()});
                }
            }
        }
        List<Backup> result = new ArrayList<>();
        try (Cursor rows = db.rawQuery("SELECT b.folder,b.hash,b.received,COUNT(c.name),b.title_id,b.owner_hash FROM backups b "
                + "JOIN containers c ON c.folder=b.folder GROUP BY b.folder ORDER BY b.received DESC", null)) {
            while (rows.moveToNext()) {
                String title = rows.getString(4);
                File archive = new File(new File(root, rows.getString(0)), SaveBackup.archiveName(title));
                if (archive.isFile()) {
                    result.add(new Backup(archive, rows.getString(1), rows.getLong(2), rows.getInt(3),
                            title, rows.getString(5)));
                }
            }
        }
        return result;
    }

    private void indexBackup(SQLiteDatabase db, File folder) throws IOException {
        String id = folder.getName();
        String title = id.startsWith("GTA-VI-") ? "PPSA01547" : id.substring(0, 9);
        File archive = new File(folder, SaveBackup.archiveName(title));
        File manifest = new File(folder, "manifest.json");
        if (!archive.isFile() || !manifest.isFile() || manifest.length() > 1024 * 1024) {
            return;
        }
        try (Cursor indexed = db.rawQuery("SELECT file_size,file_modified FROM backups WHERE folder=?",
                new String[]{id})) {
            if (indexed.moveToFirst() && indexed.getLong(0) == archive.length()
                    && indexed.getLong(1) == archive.lastModified()) {
                return;
            }
        }
        try {
            JSONObject json = new JSONObject(new String(Files.readAllBytes(manifest.toPath()), StandardCharsets.UTF_8));
            String hash = json.getString("archiveSha256");
            String ownerHash = json.optString("ownerSha256");
            JSONArray entries = json.getJSONArray("containers");
            if (!title.equals(json.getString("titleId")) || !hash.matches("[a-f0-9]{64}")
                    || (!ownerHash.isEmpty() && !ownerHash.matches("[a-f0-9]{64}"))
                    || entries.length() < 1 || entries.length() > 128 || !hash.equals(hash(archive))) {
                throw new IOException("A stored backup failed verification. Its files were preserved.");
            }
            db.beginTransaction();
            try {
                ContentValues index = new ContentValues();
                index.put("folder", id);
                index.put("hash", hash);
                String prefix = SaveBackup.folderPrefix(title);
                index.put("received", Long.parseLong(id.substring(prefix.length() + 1).split("-", 2)[0]));
                index.put("file_size", archive.length());
                index.put("file_modified", archive.lastModified());
                index.put("title_id", title);
                index.put("owner_hash", ownerHash);
                db.insertWithOnConflict("backups", null, index, SQLiteDatabase.CONFLICT_REPLACE);
                db.delete("containers", "folder=?", new String[]{id});
                for (int i = 0; i < entries.length(); i++) {
                    JSONObject entry = entries.getJSONObject(i);
                    String name = entry.getString("name");
                    String entryHash = entry.getString("sha256");
                    long size = entry.getLong("size");
                    if (!SaveBackup.validContainerName(name) || !entryHash.matches("[a-f0-9]{64}") || size < 1) {
                        throw new IOException("A stored backup manifest is invalid. Its files were preserved.");
                    }
                    ContentValues item = new ContentValues();
                    item.put("folder", id);
                    item.put("name", name);
                    item.put("bytes", size);
                    item.put("hash", entryHash);
                    db.insertOrThrow("containers", null, item);
                }
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
        } catch (JSONException | NumberFormatException error) {
            throw new IOException("A stored backup manifest is invalid. Its files were preserved.");
        }
    }

    long draft(Backup backup) {
        try (Cursor rows = getReadableDatabase().rawQuery(
                "SELECT id FROM drafts WHERE folder=? ORDER BY id DESC LIMIT 1", new String[]{backup.folder()})) {
            if (rows.moveToFirst()) {
                return rows.getLong(0);
            }
        }
        return newDraft(backup);
    }

    long newDraft(Backup backup) {
        ContentValues row = new ContentValues();
        row.put("folder", backup.folder());
        row.put("created", System.currentTimeMillis());
        return getWritableDatabase().insertOrThrow("drafts", null, row);
    }

    long[] drafts(Backup backup) {
        try (Cursor rows = getReadableDatabase().rawQuery(
                "SELECT id FROM drafts WHERE folder=? ORDER BY id DESC", new String[]{backup.folder()})) {
            long[] ids = new long[rows.getCount()];
            int index = 0;
            while (rows.moveToNext()) {
                ids[index++] = rows.getLong(0);
            }
            return ids;
        }
    }

    Imported[] files(long draft) {
        Imported[] result = new Imported[3];
        long previous = 0;
        for (int role = EDITED; role <= RETURNED; role++) {
            result[role] = latest(draft, role, previous);
            if (result[role] == null) {
                break;
            }
            previous = result[role].sequence;
        }
        return result;
    }

    private Imported latest(long draft, int role, long previous) {
        try (Cursor rows = getReadableDatabase().rawQuery("SELECT file,label,hash,id,encrypted_source FROM imports "
                + "WHERE draft_id=? AND role=? AND id>? ORDER BY id DESC LIMIT 1",
                new String[]{Long.toString(draft), Integer.toString(role), Long.toString(previous)})) {
            while (rows.moveToNext()) {
                File file = new File(new File(context.getFilesDir(), "imports"), rows.getString(0));
                if (file.isFile()) {
                    return new Imported(file, rows.getString(1), rows.getString(2), rows.getLong(3),
                            rows.getString(4));
                }
            }
        }
        return null;
    }

    Imported importZip(Uri source, int role, long draft) throws IOException {
        return storeZip(source, documentName(source), role, draft, "");
    }

    Imported saveWorkerDecode(File decoded, long draft, Imported encrypted) throws IOException {
        return storeZip(Uri.fromFile(decoded), "GarlicSaves fresh decode.zip", RETURNED, draft, encrypted.hash);
    }

    List<Imported> earlierImports() {
        List<Imported> result = new ArrayList<>();
        try (Cursor rows = getReadableDatabase().rawQuery("SELECT file,label,hash,id FROM imports "
                + "WHERE draft_id IS NULL ORDER BY id DESC", null)) {
            while (rows.moveToNext()) {
                File file = new File(new File(context.getFilesDir(), "imports"), rows.getString(0));
                if (file.isFile()) {
                    result.add(new Imported(file, rows.getString(1), rows.getString(2), rows.getLong(3), ""));
                }
            }
        }
        return result;
    }

    private Imported storeZip(Uri source, String name, int role, long draft, String encryptedSource)
            throws IOException {
        File root = new File(context.getFilesDir(), "imports");
        if (!root.isDirectory() && !root.mkdirs()) {
            throw new IOException("Could not open the local import folder.");
        }
        File pending = File.createTempFile(".import-", ".part", root);
        File stored = new File(root, UUID.randomUUID() + ".zip");
        boolean indexed = false;
        try {
            MessageDigest digest = digest();
            try (InputStream input = context.getContentResolver().openInputStream(source);
                 FileOutputStream output = new FileOutputStream(pending)) {
                if (input == null) {
                    throw new IOException("Could not read the selected file.");
                }
                byte[] buffer = new byte[65536];
                long size = 0;
                int count;
                while ((count = input.read(buffer)) != -1) {
                    size += count;
                    if (size > MAX_IMPORT) {
                        throw new IOException("The ZIP exceeds the 600 MB import limit.");
                    }
                    output.write(buffer, 0, count);
                    digest.update(buffer, 0, count);
                }
                output.getFD().sync();
            }
            try (ZipFile zip = new ZipFile(pending)) {
                if (zip.size() < 1 || zip.size() > 1024) {
                    throw new IOException("The ZIP has an invalid number of files.");
                }
            }
            String hash = GarlicWorker.hex(digest.digest());
            Files.move(pending.toPath(), stored.toPath(), StandardCopyOption.ATOMIC_MOVE);
            ContentValues row = new ContentValues();
            row.put("role", role);
            row.put("file", stored.getName());
            row.put("label", name);
            row.put("hash", hash);
            row.put("draft_id", draft);
            row.put("encrypted_source", encryptedSource);
            long sequence = getWritableDatabase().insertOrThrow("imports", null, row);
            indexed = true;
            return new Imported(stored, name, hash, sequence, encryptedSource);
        } finally {
            Files.deleteIfExists(pending.toPath());
            if (!indexed) {
                Files.deleteIfExists(stored.toPath());
            }
        }
    }

    private String documentName(Uri uri) {
        try (Cursor columns = context.getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (columns != null && columns.moveToFirst()) {
                String name = columns.getString(0);
                if (name != null && name.length() <= 160 && !name.chars().anyMatch(Character::isISOControl)) {
                    return name;
                }
            }
        }
        return "Imported ZIP";
    }

    static String hash(File source) throws IOException {
        MessageDigest digest = digest();
        try (InputStream input = Files.newInputStream(source.toPath())) {
            byte[] buffer = new byte[65536];
            int count;
            while ((count = input.read(buffer)) != -1) {
                digest.update(buffer, 0, count);
            }
        }
        return GarlicWorker.hex(digest.digest());
    }

    static MessageDigest digest() throws IOException {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (GeneralSecurityException error) {
            throw new IOException("SHA-256 is unavailable on this phone.");
        }
    }

    static String accountHash(long account) throws IOException {
        return GarlicWorker.hex(digest().digest(ByteBuffer.allocate(8).putLong(account).array()));
    }
}
