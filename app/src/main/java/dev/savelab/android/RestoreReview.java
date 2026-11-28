package dev.savelab.android;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

final class RestoreReview {
    private static final long MAX_FILE = 64L * 1024 * 1024;

    static String check(SaveLibrary.Backup original, SaveLibrary.Imported edited,
                        SaveLibrary.Imported encrypted, SaveLibrary.Imported returned,
                        String slot, long account) throws IOException {
        if (!slot.matches("SARC[0-9]{4}")) {
            throw new IOException("Enter a story slot like SARC0000.");
        }
        if (edited.hash.equals(returned.hash)) {
            throw new IOException("The two decoded ZIPs are the same archive. Import the freshly decrypted download.");
        }
        if (!"PPSA01547".equals(original.title)) {
            throw new IOException("This edit workflow supports GTA VI.");
        }
        if (!original.ownerHash.isEmpty() && !original.ownerHash.equals(SaveLibrary.accountHash(account))) {
            throw new IOException("The entered PSN account does not match the account that made this backup.");
        }
        if (!original.hash.equals(SaveLibrary.hash(original.archive))) {
            throw new IOException("The original backup failed its hash check.");
        }
        verifyImport(edited);
        verifyImport(encrypted);
        verifyImport(returned);
        String name = "SAVEDATA" + slot;
        requireContainer(original.archive, name);
        requireContainer(encrypted.archive, name);
        Map<String, String> before = readDecoded(edited, slot, account);
        Map<String, String> after = readDecoded(returned, slot, account);
        Set<String> paths = new TreeSet<>(before.keySet());
        paths.addAll(after.keySet());
        for (String path : paths) {
            if (!java.util.Objects.equals(before.get(path), after.get(path))) {
                throw new IOException("Decoded files differ at " + path + ".");
            }
        }
        return "The edited and returned files match for " + slot + " (" + paths.size() + " files).\n\n"
                + "Encrypted ZIP SHA-256\n" + encrypted.hash
                + (original.ownerHash.isEmpty() ? "\n\nThis older backup has no recorded account. A new download "
                + "will record the approved account." : "");
    }

    private static void verifyImport(SaveLibrary.Imported item) throws IOException {
        if (!item.hash.equals(SaveLibrary.hash(item.archive))) {
            throw new IOException("An imported ZIP failed its hash check.");
        }
    }

    private static void requireContainer(java.io.File archive, String slot) throws IOException {
        try (ZipFile zip = new ZipFile(archive)) {
            ZipEntry image = uniqueFile(zip, slot, "sdimg_" + slot);
            if (image.getSize() < 0x808 || image.getSize() > MAX_FILE) {
                throw new IOException("The encrypted " + slot + " container has an invalid size.");
            }
            byte[] head = new byte[0x808];
            try (java.io.DataInputStream input = new java.io.DataInputStream(zip.getInputStream(image))) {
                input.readFully(head);
            }
            if (!"pfsSKKey".equals(new String(head, 0x800, 8, StandardCharsets.US_ASCII))) {
                throw new IOException("The encrypted " + slot + " container has an invalid header.");
            }
        }
    }

    private static Map<String, String> readDecoded(SaveLibrary.Imported item, String slot, long account)
            throws IOException {
        try (ZipFile zip = new ZipFile(item.archive)) {
            ZipEntry game = uniqueFile(zip, slot);
            String name = game.getName();
            String prefix = name.substring(0, name.length() - slot.length());
            ZipEntry sfo = zip.getEntry(prefix + "sce_sys/param.sfo");
            if (sfo == null || sfo.getSize() < 20 || sfo.getSize() > 65536) {
                throw new IOException("The decoded " + slot + " needs sce_sys/param.sfo.");
            }
            try (InputStream input = zip.getInputStream(sfo)) {
                checkSfo(readBounded(input, 65536), "SAVEDATA" + slot, account);
            }
            if (game.getSize() > MAX_FILE) {
                throw new IOException("The selected story file exceeds the verification limit.");
            }
            try (InputStream input = zip.getInputStream(game)) {
                JsavDirectory.verify(input, game.getSize());
            }
            Map<String, String> hashes = new HashMap<>();
            Enumeration<? extends ZipEntry> entries = zip.entries();
            long total = 0;
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                if (entry.isDirectory() || !entry.getName().startsWith(prefix)) {
                    continue;
                }
                long size = entry.getSize();
                if (size < 0 || size > MAX_FILE || (total += size) > 128L * 1024 * 1024) {
                    throw new IOException("The selected decoded save exceeds the verification limit.");
                }
                try (InputStream input = zip.getInputStream(entry)) {
                    MessageDigest hash = SaveLibrary.digest();
                    byte[] bytes = new byte[65536];
                    long read = 0;
                    int count;
                    while ((count = input.read(bytes)) != -1) {
                        read += count;
                        if (read > size) {
                            throw new IOException("A decoded file exceeded its declared size.");
                        }
                        hash.update(bytes, 0, count);
                    }
                    if (read != size) {
                        throw new IOException("A decoded file was incomplete.");
                    }
                    hashes.put(entry.getName().substring(prefix.length()), GarlicWorker.hex(hash.digest()));
                }
            }
            return hashes;
        }
    }

    private static ZipEntry uniqueFile(ZipFile zip, String... names) throws IOException {
        ZipEntry match = null;
        Set<String> paths = new HashSet<>();
        Enumeration<? extends ZipEntry> entries = zip.entries();
        while (entries.hasMoreElements()) {
            ZipEntry entry = entries.nextElement();
            String path = entry.getName();
            if (path.startsWith("/") || path.contains("\\") || path.contains(":")
                    || path.chars().anyMatch(Character::isISOControl)
                    || Arrays.asList(path.split("/")).contains("..")
                    || !paths.add(path.toLowerCase(Locale.ROOT))) {
                throw new IOException("A selected ZIP has an unsafe or duplicate path.");
            }
            if (!entry.isDirectory()
                    && Arrays.asList(names).contains(path.substring(path.lastIndexOf('/') + 1))) {
                if (match != null) {
                    throw new IOException("A selected ZIP contains more than one copy of the slot.");
                }
                match = entry;
            }
        }
        if (match == null) {
            throw new IOException("A selected ZIP is missing " + names[0] + ".");
        }
        return match;
    }

    private static void checkSfo(byte[] bytes, String slot, long account) throws IOException {
        ByteBuffer buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        if (bytes.length < 20 || buffer.getInt(0) != 0x46535000) {
            throw new IOException("Invalid save account metadata.");
        }
        int keys = buffer.getInt(8);
        int values = buffer.getInt(12);
        int count = buffer.getInt(16);
        if (count < 1 || count > (bytes.length - 20) / 16
                || keys < 20 + 16 * count || values < keys || values > bytes.length) {
            throw new IOException("Invalid save account metadata.");
        }
        Map<String, byte[]> fields = new HashMap<>();
        for (int i = 0; i < count; i++) {
            int row = 20 + 16 * i;
            int keyOffset = buffer.getShort(row) & 0xffff;
            int offset = buffer.getInt(row + 12);
            int length = buffer.getInt(row + 4);
            if (keyOffset >= values - keys || offset < 0 || offset > bytes.length - values
                    || length < 0 || length > bytes.length - values - offset) {
                throw new IOException("Invalid save account metadata.");
            }
            int start = keys + keyOffset;
            int end = start;
            while (end < values && bytes[end] != 0) {
                end++;
            }
            if (end == start || end == values) {
                throw new IOException("Invalid save account metadata.");
            }
            String key = new String(bytes, start, end - start, StandardCharsets.US_ASCII);
            if (fields.put(key, Arrays.copyOfRange(bytes, values + offset, values + offset + length)) != null) {
                throw new IOException("Invalid save account metadata.");
            }
        }
        byte[] owner = fields.get("ACCOUNT_ID");
        if (owner == null || owner.length != 8 || ByteBuffer.wrap(owner)
                .order(ByteOrder.LITTLE_ENDIAN).getLong() != account) {
            throw new IOException("The decoded save's PSN account does not match. An account byte-order change is invalid.");
        }
        if (!Arrays.equals(fields.get("TITLE_ID"), "PPSA01547\u0000".getBytes(StandardCharsets.US_ASCII))
                || !Arrays.equals(fields.get("SAVEDATA_DIRECTORY"), (slot + "\u0000").getBytes(StandardCharsets.US_ASCII))) {
            throw new IOException("The decoded title or slot does not match.");
        }
    }

    private static byte[] readBounded(InputStream input, int limit) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (bytes.size() + count > limit) {
                throw new IOException("Save account metadata exceeded its size limit.");
            }
            bytes.write(buffer, 0, count);
        }
        return bytes.toByteArray();
    }
}
