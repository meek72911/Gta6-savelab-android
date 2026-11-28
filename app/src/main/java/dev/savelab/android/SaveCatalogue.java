package dev.savelab.android;

import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteException;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

final class SaveCatalogue {
    static final class Title {
        final String id;
        final String label;

        Title(String id, String label) {
            this.id = id;
            this.label = label;
        }

        @Override public String toString() {
            return label;
        }
    }
    static final class DownloadEntry {
        final int id;
        final String path;
        final long size;

        DownloadEntry(int id, String path, long size) {
            this.id = id;
            this.path = path;
            this.size = size;
        }
    }

    static List<Title> list(File cache, byte[] metadata, long account) throws IOException {
        return inspect(cache, metadata, account, SaveCatalogue::titles);
    }

    static DownloadEntry save(File cache, byte[] metadata, long account, String title) throws IOException {
        if (!title.matches("PPSA[0-9]{5}")) {
            throw new IOException("Choose a PS5 title from the save list.");
        }
        return inspect(cache, metadata, account, (db, user) -> {
            String path = String.format(Locale.ROOT,
                    "/user/home/%08x/savedata_prospero/%s/", user & 0xffffffffL, title);
            try (Cursor match = db.rawQuery("SELECT id, actual_size FROM dir_entry_info_tbl "
                    + "WHERE path = ? AND target_type = 3 LIMIT 2", new String[]{path})) {
                if (match.getCount() != 1 || !match.moveToFirst()) {
                    throw new IOException("The approved account does not have one matching PS5 save entry.");
                }
                long id = match.getLong(0);
                long size = match.getLong(1);
                if (id < 1 || id > Integer.MAX_VALUE || size < 1 || size > 512L * 1024 * 1024) {
                    throw new IOException("The selected backup has an invalid identifier or size.");
                }
                return new DownloadEntry((int) id, path, size);
            }
        });
    }

    private interface Query<T> {
        T read(SQLiteDatabase db, long user) throws IOException;
    }

    private static <T> T inspect(File cache, byte[] metadata, long account, Query<T> query) throws IOException {
        File catalogue = File.createTempFile("ps5-catalogue-", ".db", cache);
        try {
            try (FileOutputStream output = new FileOutputStream(catalogue)) {
                output.write(metadata);
            }
            try (SQLiteDatabase db = SQLiteDatabase.openDatabase(catalogue.getPath(), null,
                    SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS)) {
                String[] accountSelection = { Long.toString(account) };
                try (Cursor matched = db.rawQuery("SELECT DISTINCT user_id FROM user_info_tbl "
                        + "WHERE account_id = CAST(? AS INTEGER) LIMIT 2", accountSelection)) {
                    if (matched.getCount() != 1 || !matched.moveToFirst()) {
                        throw new IOException("The returned catalogue did not uniquely match the PSN account.");
                    }
                    return query.read(db, matched.getLong(0));
                }
            } catch (SQLiteException error) {
                throw new IOException("The phone could not read the PS5 catalogue.");
            }
        } finally {
            if (!catalogue.delete()) {
                catalogue.deleteOnExit();
            }
        }
    }

    private static List<Title> titles(SQLiteDatabase db, long user) {
        List<Title> titles = new ArrayList<>();
        try (Cursor rows = db.rawQuery(
                "SELECT s.title_id, MAX(a.title_name) FROM users_savedata_tbl s "
                        + "LEFT JOIN app_info_tbl a ON a.title_id = s.title_id "
                        + "WHERE s.user_id = CAST(? AS INTEGER) "
                        + "GROUP BY s.title_id ORDER BY s.title_id LIMIT 1000",
                new String[]{ Long.toString(user) })) {
            while (rows.moveToNext()) {
                String id = rows.getString(0);
                if (id == null || !id.matches("(PPSA|CUSA)[0-9]{5}")) {
                    continue;
                }
                String name = rows.getString(1);
                if (name == null || name.trim().isEmpty() || name.length() > 128
                        || name.chars().anyMatch(Character::isISOControl)) {
                    titles.add(new Title(id, id));
                } else {
                    titles.add(new Title(id, name + " · " + id));
                }
            }
        }
        return titles;
    }
}
