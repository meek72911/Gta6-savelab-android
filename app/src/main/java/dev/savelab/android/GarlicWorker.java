package dev.savelab.android;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.HttpsURLConnection;

final class GarlicWorker {
    private static final String JOBS = "https://garlicsaves.com/api/v1/jobs";
    private static final char[] HEX = "0123456789abcdef".toCharArray();
    private static final long MAX_DECODE_ZIP = 100L * 1024 * 1024;
    private final String workerKey;
    private final TransferOperation operation;

    GarlicWorker(String workerKey, TransferOperation operation) throws IOException {
        if (workerKey.isEmpty() || workerKey.length() > 512 || workerKey.matches("(?s).*\\s.*")) {
            throw new IOException("Authorize this phone with GarlicSaves first.");
        }
        this.workerKey = workerKey;
        this.operation = operation;
    }

    static final class SessionKeys {
        final byte[] sendKey, receiveKey, sendNonce, receiveNonce;

        SessionKeys(JSONObject result) throws IOException {
            sendKey = decodeHex(result.optString("key1"), 16);
            receiveKey = decodeHex(result.optString("key2"), 16);
            sendNonce = decodeHex(result.optString("nonce1"), 4);
            receiveNonce = decodeHex(result.optString("nonce2"), 4);
        }
    }

    SessionKeys session(byte[] client, byte[] server) throws IOException, InterruptedException {
        String boundary = "SaveLab-" + UUID.randomUUID();
        String form = field(boundary, "operation", "ppr_derive")
                + field(boundary, "client_value", hex(client))
                + field(boundary, "server_value", hex(server))
                + "--" + boundary + "--\r\n";
        Job job = jobReference(request("", form, boundary, ""));
        await(job, 120);
        return new SessionKeys(request("/" + job.id + "/result", null, null, job.token));
    }

    Job submitDecode(SaveLibrary.Imported encrypted) throws IOException {
        if (!encrypted.hash.equals(SaveLibrary.hash(encrypted.archive))) {
            throw new IOException("The selected encrypted ZIP failed its hash check.");
        }
        operation.check();
        long length = encrypted.archive.length();
        if (length < 1 || length > MAX_DECODE_ZIP) {
            throw new IOException("Direct verification supports encrypted ZIPs up to 100 MiB. Use the website for larger files.");
        }
        String boundary = "SaveLab-" + UUID.randomUUID();
        byte[] part = (field(boundary, "operation", "decrypt")
                + field(boundary, "include_sce_sys", "true")
                + "--" + boundary + "\r\nContent-Disposition: form-data; name=\"files\"; "
                + "filename=\"encrypted-save.zip\"\r\nContent-Type: application/zip\r\n\r\n")
                .getBytes(StandardCharsets.US_ASCII);
        byte[] closing = ("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.US_ASCII);
        HttpsURLConnection create = connect("", "");
        create.setRequestMethod("POST");
        create.setDoOutput(true);
        create.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
        create.setFixedLengthStreamingMode(part.length + length + closing.length);
        JSONObject submitted;
        try (TransferOperation.Registration ignored = operation.watch(create::disconnect)) {
            try (OutputStream output = create.getOutputStream();
                 InputStream input = Files.newInputStream(encrypted.archive.toPath())) {
                MessageDigest sha = SaveLibrary.digest();
                output.write(part);
                if (copyBounded(input, output, length, sha) != length
                        || !encrypted.hash.equals(hex(sha.digest()))) {
                    throw new IOException("The selected encrypted ZIP failed its hash check.");
                }
                output.write(closing);
            }
            if (create.getResponseCode() == 403) {
                throw new IOException("GarlicSaves has not enabled save processing for this phone's worker key. "
                        + "Use the website to decrypt, then import the returned ZIP.");
            }
            submitted = readJson(create);
        } finally {
            create.disconnect();
        }
        return jobReference(submitted);
    }

    void finishDecode(Job job, File decoded) throws IOException, InterruptedException {
        await(job, 180);
        HttpsURLConnection result = connect("/" + job.id + "/result", job.token);
        result.setRequestProperty("Accept", "application/zip, application/octet-stream");
        try (TransferOperation.Registration ignored = operation.watch(result::disconnect)) {
            requireSuccess(result);
            try (InputStream input = result.getInputStream();
                 FileOutputStream output = new FileOutputStream(decoded)) {
                copyBounded(input, output, MAX_DECODE_ZIP, null);
                output.getFD().sync();
            }
        } finally {
            result.disconnect();
        }
    }

    private long copyBounded(InputStream input, OutputStream output, long limit, MessageDigest digest)
            throws IOException {
        byte[] buffer = new byte[65536];
        long total = 0;
        int count;
        while ((count = input.read(buffer)) != -1) {
            operation.check();
            total += count;
            if (total > limit) {
                throw new IOException("The GarlicSaves ZIP exceeded its size limit.");
            }
            if (digest != null) {
                digest.update(buffer, 0, count);
            }
            output.write(buffer, 0, count);
        }
        return total;
    }

    static final class Job {
        final String id;
        final String token;

        Job(String id, String token) {
            this.id = id;
            this.token = token;
        }
    }

    private static Job jobReference(JSONObject job) throws IOException {
        String jobId = job.optString("job_id");
        String jobToken = job.optString("job_token");
        if (!jobId.matches("[a-zA-Z0-9_-]{1,100}") || jobToken.length() > 512
                || jobToken.matches("(?s).*\\s.*")) {
            throw new IOException("GarlicSaves returned an invalid job reference.");
        }
        return new Job(jobId, jobToken);
    }

    static final class FinishedWithoutResult extends IOException {
        FinishedWithoutResult() {
            super("The GarlicSaves job ended without a result.");
        }
    }

    private void await(Job job, int timeoutSeconds) throws IOException, InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSeconds);
        while (System.nanoTime() < deadline) {
            operation.check();
            String status = request("/" + job.id, null, null, job.token).optString("status");
            switch (status) {
                case "done":
                    return;
                case "failed":
                case "canceled":
                    throw new FinishedWithoutResult();
                case "queued":
                case "pending":
                case "running":
                case "processing":
                    TimeUnit.SECONDS.sleep(1);
                    break;
                default:
                    throw new IOException("GarlicSaves returned an unknown job status.");
            }
        }
        throw new IOException("Timed out waiting for a GarlicSaves worker.");
    }

    static byte[] decodeHex(String value, int bytes) throws IOException {
        if (!value.matches("[a-fA-F0-9]{" + bytes * 2 + "}")) {
            throw new IOException("Invalid transfer data.");
        }
        byte[] result = new byte[bytes];
        for (int i = 0; i < bytes; i++) {
            result[i] = (byte) Integer.parseInt(value.substring(i * 2, i * 2 + 2), 16);
        }
        return result;
    }

    private HttpsURLConnection connect(String path, String jobToken) throws IOException {
        HttpsURLConnection connection = (HttpsURLConnection) new URL(JOBS + path).openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(8000);
        connection.setReadTimeout(10000);
        connection.setRequestProperty("Accept", "application/json");
        connection.setRequestProperty("X-Worker-Key", workerKey);
        if (!jobToken.isEmpty()) {
            connection.setRequestProperty("X-Job-Token", jobToken);
        }
        return connection;
    }

    private JSONObject request(String path, String form, String boundary, String jobToken) throws IOException {
        HttpsURLConnection connection = connect(path, jobToken);
        try (TransferOperation.Registration ignored = operation.watch(connection::disconnect)) {
            if (form != null) {
                byte[] bytes = form.getBytes(StandardCharsets.US_ASCII);
                connection.setRequestMethod("POST");
                connection.setDoOutput(true);
                connection.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
                connection.setFixedLengthStreamingMode(bytes.length);
                try (OutputStream output = connection.getOutputStream()) {
                    output.write(bytes);
                }
            }
            return readJson(connection);
        } finally {
            connection.disconnect();
        }
    }

    private JSONObject readJson(HttpsURLConnection connection) throws IOException {
        requireSuccess(connection);
        try (InputStream input = connection.getInputStream();
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            copyBounded(input, output, 512 * 1024, null);
            return new JSONObject(output.toString("UTF-8"));
        } catch (JSONException error) {
            throw new IOException("GarlicSaves returned an invalid response.");
        }
    }

    private static void requireSuccess(HttpsURLConnection connection) throws IOException {
        int status = connection.getResponseCode();
        if (status < 200 || status >= 300) {
            throw new IOException("GarlicSaves worker returned HTTP " + status + ".");
        }
    }

    private static String field(String boundary, String name, String value) {
        return "--" + boundary + "\r\nContent-Disposition: form-data; name=\"" + name
                + "\"\r\n\r\n" + value + "\r\n";
    }

    static String hex(byte[] bytes) {
        StringBuilder result = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            result.append(HEX[(value & 0xff) >>> 4]).append(HEX[value & 0xf]);
        }
        return result.toString();
    }
}
