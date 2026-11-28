package dev.savelab.android;

import android.net.Network;

import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Worker-backed, read-only catalogue browse on the verified protocol family. */
final class Ps5Browse {
    private static final int APPROVAL = 0x91;
    private static final int PREPARE_METADATA = 0xa0;
    private static final int GET_METADATA = 0xb2;
    private static final int MAX_RECORD = 4 * 1024 * 1024;
    private static final int MAX_METADATA = 16 * 1024 * 1024;
    private static final SecureRandom RANDOM = new SecureRandom();

    static long parseAccount(String value) throws IOException {
        if (!value.matches("[0-9]{1,20}")) {
            throw new IOException("Enter your decimal PSN account ID.");
        }
        try {
            long account = Long.parseUnsignedLong(value);
            if (account != 0) {
                return account;
            }
        } catch (NumberFormatException ignored) {
            // Out of the unsigned 64-bit range.
        }
        throw new IOException("Enter a valid nonzero PSN account ID.");
    }

    static byte[] readCatalogue(Network network, Ps5Discovery.Console selected, long account,
                                GarlicWorker worker, TransferOperation operation, Consumer<String> status)
            throws IOException, GeneralSecurityException, InterruptedException {
        return withCatalogue(network, selected, account, worker, operation, status, (channel, metadata) -> metadata);
    }

    static SaveBackup.Result downloadSave(Network network, Ps5Discovery.Console selected, long account,
                                          GarlicWorker worker, File cache, File files, String title,
                                          TransferOperation operation, Consumer<String> status)
            throws IOException, GeneralSecurityException, InterruptedException {
        return withCatalogue(network, selected, account, worker, operation, status, (data, metadata) -> {
            SaveCatalogue.DownloadEntry entry = SaveCatalogue.save(cache, metadata, account, title);
            File backups = new File(files, "backups");
            if ((!backups.isDirectory() && !backups.mkdirs())
                    || backups.getUsableSpace() < entry.size + 2L * 1024 * 1024) {
                throw new IOException("The phone does not have enough space for this backup.");
            }
            status.accept("Downloading the original " + title + " backup…");
            int request = data.request(GET_METADATA, littleEndian(8).putInt(2).putInt(entry.id).array());
            requireSuccess("PS5 save download", data.response(GET_METADATA, request, 64 * 1024).result);
            return SaveBackup.write(backups, entry, title, SaveLibrary.accountHash(account),
                    data::receive, operation, status);
        });
    }

    private interface CatalogueAction<T> {
        T run(Channel data, byte[] metadata) throws IOException, GeneralSecurityException;
    }

    static void diagnoseApproval(Network network, Ps5Discovery.Console selected, long account,
                                 GarlicWorker worker, TransferOperation operation, Consumer<String> status)
            throws IOException, GeneralSecurityException, InterruptedException {
        Ps5Discovery.Console console = identifyAndStart(network, selected, operation);
        try (Channel commands = new Channel(network, console.address, 1004, worker, operation)) {
            requestApproval(commands, console, account, status);
            status.accept("PS5 account approval returned 0x00. Closed without requesting metadata.");
        }
    }

    private static void requestApproval(Channel commands, Ps5Discovery.Console console, long account,
                                        Consumer<String> status)
            throws IOException, GeneralSecurityException {
        int sequence = commands.request(APPROVAL, approvalBody(console, account));
        Reply approval = commands.response(APPROVAL, sequence, 64 * 1024);
        if (approval.result == 0x21) {
            status.accept("Press the PS5 power button briefly until it beeps, then release.");
            approval = commands.response(APPROVAL, sequence, 64 * 1024);
        }
        requireSuccess("PS5 approval", approval.result);
    }

    private static <T> T withCatalogue(Network network, Ps5Discovery.Console selected, long account,
                                        GarlicWorker worker, TransferOperation operation,
                                        Consumer<String> status, CatalogueAction<T> action)
            throws IOException, GeneralSecurityException, InterruptedException {
        if (!"14230000".equalsIgnoreCase(selected.firmware)) {
            throw new IOException("This test build supports firmware 14.23.");
        }
        Ps5Discovery.Console console = identifyAndStart(network, selected, operation);
        status.accept("Opening the PS5 approval channel through GarlicSaves…");
        try (Channel commands = new Channel(network, console.address, 1004, worker, operation)) {
            requestApproval(commands, console, account, status);
            status.accept("PS5 approved the browse. Opening the metadata channel…");
            try (Channel data = new Channel(network, console.address, 1005, worker, operation)) {
                int prepare = data.request(PREPARE_METADATA, littleEndian(8).putLong(11).array());
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(120);
                Reply prepared;
                do {
                    prepared = data.response(PREPARE_METADATA, prepare, 64 * 1024);
                    if (prepared.result == 0x23 && System.nanoTime() < deadline) {
                        Thread.sleep(250);
                    } else {
                        break;
                    }
                } while (true);
                requireSuccess("PS5 metadata preparation", prepared.result);
                int read = data.request(GET_METADATA, littleEndian(8).putInt(1).putInt(1).array());
                Reply catalogue = data.response(GET_METADATA, read, MAX_METADATA);
                requireSuccess("PS5 metadata request", catalogue.result);
                if (catalogue.body.length < 100 || !new String(catalogue.body, 0, 16,
                        StandardCharsets.US_ASCII).equals("SQLite format 3\u0000")) {
                    throw new IOException("The PS5 did not return a valid catalogue file.");
                }
                return action.run(data, catalogue.body);
            }
        }
    }

    private static Ps5Discovery.Console identifyAndStart(Network network, Ps5Discovery.Console selected,
                                                          TransferOperation operation)
            throws IOException {
        try (DatagramSocket socket = new DatagramSocket();
             TransferOperation.Registration ignored = operation.watch(socket)) {
            network.bindSocket(socket);
            List<Ps5Discovery.Console> matches =
                    Ps5Discovery.find(socket, selected.address, Collections.emptyList());
            if (matches.isEmpty()) {
                throw new IOException("The selected PS5 did not reply.");
            }
            Ps5Discovery.Console console = matches.get(0);
            if (!console.hostId.equalsIgnoreCase(selected.hostId)
                    || !console.firmware.equalsIgnoreCase(selected.firmware) || console.standby) {
                throw new IOException("The selected PS5 changed or is on standby. Find it again.");
            }
            socket.connect(console.address, 1006);
            socket.setSoTimeout(5000);
            byte[] request = "LAUNCH4 * HTTP/1.1\ndevice-discovery-protocol-version:00030000\n"
                    .getBytes(StandardCharsets.US_ASCII);
            socket.send(new DatagramPacket(request, request.length));
            byte[] buffer = new byte[4096];
            DatagramPacket response = new DatagramPacket(buffer, buffer.length);
            try {
                socket.receive(response);
            } catch (SocketTimeoutException timeout) {
                throw new IOException("PS5 Data Transfer did not answer the start request.");
            }
            String line = new String(buffer, 0, response.getLength(), StandardCharsets.US_ASCII)
                    .split("\\r?\\n", 2)[0];
            if (!line.matches("HTTP/1\\.1 (200|620)( .*)?")) {
                throw new IOException("The PS5 rejected the Data Transfer start request.");
            }
            return console;
        }
    }

    private static byte[] approvalBody(Ps5Discovery.Console console, long account)
            throws IOException, GeneralSecurityException {
        byte[] owner = ByteBuffer.allocate(8).putLong(account).array();
        byte[] approval = MessageDigest.getInstance("SHA-256").digest(owner);
        byte[] host = GarlicWorker.decodeHex(console.hostId, 6);
        int firmware = (int) Long.parseLong(console.firmware, 16);
        ByteBuffer body = littleEndian(88);
        body.put(approval).put(host);
        // Fixed request fields from v0.4.0. Identity comes only from this console and account.
        body.putInt(40, 300).putInt(44, 3).putInt(48, 0x284).putInt(52, 1);
        body.put(56, (byte) 'n').put(57, (byte) 'p');
        body.putInt(76, firmware).putInt(80, 1).putInt(84, firmware);
        return body.array();
    }

    private static void requireSuccess(String operation, int result) throws IOException {
        if (result != 0) {
            String details = operation.equals("PS5 approval") && result == 0x11
                    ? " Check that the account belongs to this PS5." : "";
            throw new IOException(String.format(Locale.ROOT, "%s returned 0x%02x.%s",
                    operation, result, details));
        }
    }

    private static ByteBuffer littleEndian(int size) {
        return ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static ByteBuffer readHeader(byte[] bytes) {
        return ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
    }

    private static final class Reply {
        final int result;
        final byte[] body;

        Reply(int result, byte[] body) {
            this.result = result;
            this.body = body;
        }
    }

    private static final class Channel implements AutoCloseable {
        private final Socket socket = new Socket();
        private final DataInputStream input;
        private final OutputStream output;
        private final GarlicWorker.SessionKeys keys;
        private final TransferOperation.Registration registration;
        private long sendSequence;
        private long receiveSequence;
        private int nextCommand = 1;

        Channel(Network network, InetAddress host, int port, GarlicWorker worker, TransferOperation operation)
                throws IOException, GeneralSecurityException, InterruptedException {
            registration = operation.watch(socket);
            try {
                network.bindSocket(socket);
                socket.connect(new InetSocketAddress(host, port), 10000);
                socket.setSoTimeout(180000);
                input = new DataInputStream(socket.getInputStream());
                output = socket.getOutputStream();
                byte[] client = new byte[16];
                RANDOM.nextBytes(client);
                output.write(Arrays.copyOf(client, 64));
                keys = worker.session(client, Arrays.copyOf(readExact(64), 16));
                send(new byte[0]);
            } catch (IOException | GeneralSecurityException | InterruptedException error) {
                registration.close();
                try {
                    socket.close();
                } catch (IOException closeError) {
                    error.addSuppressed(closeError);
                }
                throw error;
            }
        }

        int request(int type, byte[] body) throws IOException, GeneralSecurityException {
            int sequence = nextCommand++;
            send(littleEndian(16).put((byte) type).put((byte) sequence)
                    .putShort((short) 0x140).putInt(0).putLong(body.length).array());
            send(body);
            return sequence;
        }

        Reply response(int type, int sequence, int limit) throws IOException, GeneralSecurityException {
            byte[] header = receive();
            if (header.length != 16 || (header[0] & 0xff) != type || (header[1] & 0xff) != sequence) {
                throw new IOException("The encrypted PS5 response did not match the request.");
            }
            ByteBuffer fields = readHeader(header);
            int result = fields.getInt(4);
            long size = fields.getLong(8);
            if (size < 0 || size > limit) {
                throw new IOException("The PS5 response exceeded the catalogue size limit.");
            }
            byte[] body = new byte[(int) size];
            int position = 0;
            while (position < body.length) {
                byte[] record = receive();
                if (record.length == 0 || record.length > body.length - position) {
                    throw new IOException("The PS5 returned an invalid response length.");
                }
                System.arraycopy(record, 0, body, position, record.length);
                position += record.length;
            }
            return new Reply(result, body);
        }

        private void send(byte[] data) throws IOException, GeneralSecurityException {
            int padding = 16 - data.length % 16;
            byte[] plaintext = Arrays.copyOf(data, data.length + padding);
            plaintext[plaintext.length - 1] = (byte) padding;
            long sequence = sendSequence++;
            byte[] header = littleEndian(24).putLong(8).putLong(sequence).putLong(plaintext.length).array();
            Cipher cipher = cipher(Cipher.ENCRYPT_MODE, keys.sendKey, keys.sendNonce, sequence, header);
            output.write(header);
            output.write(cipher.doFinal(plaintext));
        }

        private byte[] receive() throws IOException, GeneralSecurityException {
            byte[] header = readExact(24);
            ByteBuffer fields = readHeader(header);
            long sequence = receiveSequence++;
            long size = fields.getLong(16);
            if (fields.getLong(0) != 8 || fields.getLong(8) != sequence
                    || size < 16 || size > MAX_RECORD || size % 16 != 0) {
                throw new IOException("The PS5 returned an invalid encrypted record header.");
            }
            Cipher cipher = cipher(Cipher.DECRYPT_MODE, keys.receiveKey, keys.receiveNonce, sequence, header);
            byte[] plaintext = cipher.doFinal(readExact((int) size + 16));
            int padding = plaintext[plaintext.length - 1] & 0xff;
            if (padding < 1 || padding > 16) {
                throw new IOException("The PS5 returned invalid encrypted data.");
            }
            return Arrays.copyOf(plaintext, plaintext.length - padding);
        }

        private byte[] readExact(int size) throws IOException {
            byte[] data = new byte[size];
            input.readFully(data);
            return data;
        }

        private static Cipher cipher(int mode, byte[] key, byte[] prefix, long sequence, byte[] header)
                throws GeneralSecurityException {
            byte[] nonce = littleEndian(12).put(prefix).putLong(sequence).array();
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
            cipher.updateAAD(header);
            return cipher;
        }

        @Override
        public void close() throws IOException {
            try {
                socket.close();
            } finally {
                registration.close();
            }
        }
    }
}
