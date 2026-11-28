package dev.savelab.android;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

public final class JsavDirectoryTest {
    public static void main(String[] args) throws IOException {
        for (String path : args) {
            try (ZipFile fixture = new ZipFile(path)) {
                ZipEntry slot = fixture.stream().filter(entry -> entry.getName().endsWith("/SARC0004"))
                        .findFirst().orElseThrow(() -> new IOException("SARC0004 fixture is missing"));
                byte[] data;
                try (java.io.InputStream input = fixture.getInputStream(slot)) {
                    data = input.readAllBytes();
                }
                byte[] original = data.clone();
                if (JsavDirectory.verify(new ByteArrayInputStream(data), data.length) != 82
                        || !Arrays.equals(data, original)) {
                    throw new AssertionError("Expected 82 sections and unchanged fixture bytes");
                }
                byte[] overlap = data.clone();
                ByteBuffer directory = ByteBuffer.wrap(overlap).order(ByteOrder.LITTLE_ENDIAN);
                directory.putInt(48, directory.getInt(28));
                rejects(overlap);
                byte[] overflow = data.clone();
                ByteBuffer.wrap(overflow).order(ByteOrder.LITTLE_ENDIAN).putInt(32, -1);
                rejects(overflow);
                rejects(Arrays.copyOf(data, 17));
                System.out.println("PASS " + new java.io.File(path).getName()
                        + " 82 sections, unchanged bytes, overlap/overflow/truncation rejected");
            }
        }
    }

    private static void rejects(byte[] data) {
        try {
            JsavDirectory.verify(new ByteArrayInputStream(data), data.length);
        } catch (IOException expected) {
            return;
        }
        throw new AssertionError("Invalid directory was accepted");
    }
}
