package dev.savelab.android;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

final class SaveBackup {
    private static final String MANIFEST = "manifest.json";
    private static final byte[] PFS_MARKER = "pfsSKKey".getBytes(StandardCharsets.US_ASCII);

    interface ReadRecord {
        byte[] next() throws IOException, GeneralSecurityException;
    }

    static final class Result {
        final File file;
        final int containers;
        final long bytes;
        final String sha256;

        Result(File file, int containers, long bytes, String sha256) {
            this.file = file;
            this.containers = containers;
            this.bytes = bytes;
            this.sha256 = sha256;
        }
    }

    static Result write(File root, SaveCatalogue.DownloadEntry entry, String title, String ownerHash,
                        ReadRecord incoming, TransferOperation operation, Consumer<String> status)
            throws IOException, GeneralSecurityException {
        File pending = Files.createTempDirectory(root.toPath(), ".pending-").toFile();
        String archiveName = archiveName(title);
        File archive = new File(pending, archiveName);
        File manifest = new File(pending, MANIFEST);
        Map<String, String> hashes = new LinkedHashMap<>();
        Map<String, Long> sizes = new LinkedHashMap<>();
        long received = 0;
        try {
            try (FileOutputStream output = new FileOutputStream(archive);
                 ZipOutputStream zip = new ZipOutputStream(output)) {
                zip.setLevel(Deflater.NO_COMPRESSION);
                while (true) {
                    operation.check();
                    byte[] header = incoming.next();
                    ByteBuffer fields = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
                    if (header.length != 1304 || fields.getInt(0) != 0x35504647
                            || fields.getInt(4) != entry.id) {
                        throw new IOException("The console sent an unexpected save file header.");
                    }
                    if (header[274] != 0) {
                        break;
                    }
                    int end = 276;
                    while (end < 1300 && header[end] != 0) {
                        end++;
                    }
                    String path = new String(header, 276, end - 276, StandardCharsets.UTF_8);
                    if (end == 1300 || !path.startsWith(entry.path)) {
                        throw new IOException("The console returned a file outside the selected save.");
                    }
                    String name = path.substring(entry.path.length());
                    long size = fields.getLong(240);
                    if (!validContainerName(name)
                            || hashes.containsKey(name) || hashes.size() >= 128
                            || size < 0x808 || size > entry.size - received) {
                        throw new IOException("The console returned an unexpected save name or size.");
                    }
                    status.accept("Downloading " + title + " · " + hashes.size() + " containers received…");
                    zip.putNextEntry(new ZipEntry(name));
                    hashes.put(name, copyContainer(zip, incoming, size));
                    sizes.put(name, size);
                    zip.closeEntry();
                    received += size;
                }
                if (hashes.isEmpty() || received != entry.size) {
                    throw new IOException("The download did not match the size in the save catalogue.");
                }
                zip.finish();
                output.getFD().sync();
            }

            status.accept("Verifying the original backup on this phone…");
            verify(archive, hashes, sizes);
            String archiveHash;
            try (InputStream input = Files.newInputStream(archive.toPath())) {
                archiveHash = digest(input);
            }
            writeManifest(manifest, hashes, sizes, archiveHash, title, ownerHash);
            File saved = new File(root, folderPrefix(title) + "-" + Instant.now().toEpochMilli() + "-" + UUID.randomUUID());
            synchronized (operation) {
                operation.check();
                Files.move(pending.toPath(), saved.toPath(), StandardCopyOption.ATOMIC_MOVE);
            }
            return new Result(new File(saved, archiveName), hashes.size(), received, archiveHash);
        } finally {
            Files.deleteIfExists(archive.toPath());
            Files.deleteIfExists(manifest.toPath());
            Files.deleteIfExists(pending.toPath());
        }
    }

    static String archiveName(String title) {
        return folderPrefix(title) + "-original.zip";
    }

    static String folderPrefix(String title) {
        return "PPSA01547".equals(title) ? "GTA-VI" : title;
    }

    static boolean validContainerName(String name) {
        return name.matches("sdimg_[A-Za-z0-9_][A-Za-z0-9_-]{0,79}");
    }

    private static String copyContainer(ZipOutputStream zip, ReadRecord incoming, long size)
            throws IOException, GeneralSecurityException {
        byte[] prefix = new byte[0x808];
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        long offset = 0;
        while (offset < size) {
            if (Thread.currentThread().isInterrupted()) {
                throw new IOException("Save download canceled.");
            }
            byte[] block = incoming.next();
            long remaining = size - offset;
            if (block.length == 0 || block.length > remaining + 15) {
                throw new IOException("The console returned an invalid save data length.");
            }
            int count = (int) Math.min(remaining, block.length);
            for (int i = count; i < block.length; i++) {
                if (block[i] != 0) {
                    throw new IOException("The console returned extra save data.");
                }
            }
            if (offset < prefix.length) {
                System.arraycopy(block, 0, prefix, (int) offset, (int) Math.min(count, prefix.length - offset));
            }
            zip.write(block, 0, count);
            digest.update(block, 0, count);
            offset += count;
        }
        if (!Arrays.equals(Arrays.copyOfRange(prefix, 0x800, 0x808), PFS_MARKER)) {
            throw new IOException("A downloaded container has an unrecognized PS5 header.");
        }
        return GarlicWorker.hex(digest.digest());
    }

    private static void verify(File archive, Map<String, String> hashes, Map<String, Long> sizes)
            throws IOException, GeneralSecurityException {
        try (ZipFile zip = new ZipFile(archive)) {
            if (zip.size() != hashes.size()) {
                throw new IOException("Backup verification found a different number of files.");
            }
            for (Map.Entry<String, String> saved : hashes.entrySet()) {
                ZipEntry item = zip.getEntry(saved.getKey());
                if (item == null || item.getSize() != sizes.get(saved.getKey())) {
                    throw new IOException("Backup verification found a missing or incomplete container.");
                }
                try (InputStream input = zip.getInputStream(item)) {
                    if (!saved.getValue().equals(digest(input))) {
                        throw new IOException("Backup verification found a hash mismatch.");
                    }
                }
            }
        }
    }

    private static String digest(InputStream stream) throws IOException, GeneralSecurityException {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] buffer = new byte[65536];
        int count;
        while ((count = stream.read(buffer)) != -1) {
            digest.update(buffer, 0, count);
        }
        return GarlicWorker.hex(digest.digest());
    }

    private static void writeManifest(File file, Map<String, String> hashes,
                                      Map<String, Long> sizes, String archiveHash, String title,
                                      String ownerHash) throws IOException {
        try {
            JSONArray entries = new JSONArray();
            for (Map.Entry<String, String> item : hashes.entrySet()) {
                entries.put(new JSONObject().put("name", item.getKey())
                        .put("size", sizes.get(item.getKey())).put("sha256", item.getValue()));
            }
            JSONObject manifest = new JSONObject().put("titleId", title).put("ownerSha256", ownerHash)
                    .put("archiveSha256", archiveHash).put("containers", entries);
            try (FileOutputStream output = new FileOutputStream(file)) {
                output.write(manifest.toString(2).getBytes(StandardCharsets.UTF_8));
                output.getFD().sync();
            }
        } catch (JSONException error) {
            throw new IOException("Could not write the verified backup manifest.");
        }
    }
}
