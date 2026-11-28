package dev.savelab.android;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Reads the JSAV section table without rewriting section bytes or unknown fields. */
final class JsavDirectory {
    private static final int HEADER_SIZE = 16;
    private static final int RECORD_SIZE = 20;
    private static final int MAX_SECTIONS = 4096;

    static int verify(InputStream stream, long fileSize) throws IOException {
        DataInputStream input = new DataInputStream(stream);
        if (fileSize < HEADER_SIZE || input.readInt() != 0x4a534156) {
            throw new IOException("The selected story file is not decoded JSAV.");
        }
        int version = Integer.reverseBytes(input.readInt());
        if (version != 3) {
            throw new IOException("This JSAV version is unsupported: " + Integer.toUnsignedString(version));
        }
        long count = Integer.toUnsignedLong(Integer.reverseBytes(input.readInt()))
                + Integer.toUnsignedLong(Integer.reverseBytes(input.readInt()));
        long directoryEnd = HEADER_SIZE + count * RECORD_SIZE;
        if (count < 1 || count > MAX_SECTIONS || directoryEnd > fileSize) {
            throw new IOException("The JSAV section directory is out of bounds.");
        }
        List<long[]> ranges = new ArrayList<>((int) count);
        byte[] record = new byte[RECORD_SIZE];
        ByteBuffer fields = ByteBuffer.wrap(record).order(ByteOrder.LITTLE_ENDIAN);
        for (int index = 0; index < count; index++) {
            input.readFully(record);
            long start = Integer.toUnsignedLong(fields.getInt(12));
            long length = Integer.toUnsignedLong(fields.getInt(16));
            if (start < directoryEnd || start > fileSize || length > fileSize - start) {
                throw new IOException("A JSAV section is outside the story file.");
            }
            if (length > 0) {
                ranges.add(new long[]{start, start + length});
            }
        }
        ranges.sort(Comparator.comparingLong(range -> range[0]));
        long end = directoryEnd;
        for (long[] range : ranges) {
            if (range[0] < end) {
                throw new IOException("The JSAV section directory contains overlapping sections.");
            }
            end = range[1];
        }
        return (int) count;
    }
}
