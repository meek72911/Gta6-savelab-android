package dev.savelab.android;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.util.concurrent.TimeUnit;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.net.ssl.HttpsURLConnection;

final class GarlicAuthorization {
    private static final URI ORIGIN = URI.create("https://garlicsaves.com");
    private static final String KEY_ALIAS = "savelab.worker.authorization";
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";

    static final class Pending {
        private final String deviceCode;
        final String userCode;
        final URI verificationUri;
        final int interval;
        final long deadline;

        Pending(String deviceCode, String userCode, URI verificationUri, int interval, long deadline) {
            this.deviceCode = deviceCode;
            this.userCode = userCode;
            this.verificationUri = verificationUri;
            this.interval = interval;
            this.deadline = deadline;
        }
    }

    private static final class Reply {
        final int status;
        final JSONObject body;

        Reply(int status, JSONObject body) {
            this.status = status;
            this.body = body;
        }
    }

    static Pending begin() throws IOException, JSONException {
        Reply reply = post("/api/v1/device/code", new JSONObject().put("name", "SaveLab Android"));
        if (reply.status < 200 || reply.status >= 300) {
            throw new IOException("GarlicSaves could not start authorization (HTTP " + reply.status + ").");
        }
        URI verify = ORIGIN.resolve(reply.body.getString("verification_uri"));
        if (!"https".equalsIgnoreCase(verify.getScheme())
                || !("garlicsaves.com".equalsIgnoreCase(verify.getHost())
                || "www.garlicsaves.com".equalsIgnoreCase(verify.getHost()))
                || verify.getUserInfo() != null || (verify.getPort() != -1 && verify.getPort() != 443)) {
            throw new IOException("GarlicSaves returned an unexpected approval address.");
        }
        String userCode = reply.body.getString("user_code");
        String deviceCode = reply.body.getString("device_code");
        if (userCode.isEmpty() || userCode.length() > 32 || deviceCode.isEmpty()) {
            throw new IOException("GarlicSaves returned an invalid approval code.");
        }
        int interval = Math.max(3, Math.min(60, reply.body.optInt("interval", 3)));
        int expires = Math.max(0, Math.min(600, reply.body.optInt("expires_in", 600)));
        return new Pending(deviceCode, userCode, verify, interval,
                System.nanoTime() + TimeUnit.SECONDS.toNanos(expires));
    }

    static JSONObject awaitApproval(Pending pending)
            throws IOException, JSONException, InterruptedException {
        int interval = pending.interval;
        while (System.nanoTime() < pending.deadline) {
            TimeUnit.NANOSECONDS.sleep(Math.min(TimeUnit.SECONDS.toNanos(interval),
                    Math.max(0, pending.deadline - System.nanoTime())));
            if (System.nanoTime() >= pending.deadline) {
                break;
            }
            Reply reply = post("/api/v1/device/token",
                    new JSONObject().put("device_code", pending.deviceCode));
            if (reply.status == 202 && "authorization_pending".equals(reply.body.optString("status"))) {
                continue;
            }
            if (reply.status == 429) {
                interval = Math.min(60, interval + 5);
                continue;
            }
            if (reply.status < 200 || reply.status >= 300
                    || !"authorized".equals(reply.body.optString("status"))) {
                throw new IOException("GarlicSaves authorization failed (HTTP " + reply.status + ").");
            }
            String key = reply.body.optString("worker_key");
            String installation = reply.body.optString("installation_id");
            if (key.isEmpty() || installation.isEmpty()) {
                throw new IOException("GarlicSaves returned incomplete authorization.");
            }
            return new JSONObject().put("worker_key", key).put("installation_id", installation);
        }
        throw new IOException("GarlicSaves approval expired. Try again.");
    }

    static void save(Context context, JSONObject credential) throws GeneralSecurityException, IOException {
        KeyStore store = keyStore();
        SecretKey key = (SecretKey) store.getKey(KEY_ALIAS, null);
        if (key == null) {
            KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
            generator.init(new KeyGenParameterSpec.Builder(KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
            key = generator.generateKey();
        }
        Cipher cipher = Cipher.getInstance(TRANSFORMATION);
        cipher.init(Cipher.ENCRYPT_MODE, key);
        byte[] data = cipher.doFinal(credential.toString().getBytes(StandardCharsets.UTF_8));
        if (!preferences(context).edit().putString("credential", Base64.encodeToString(data, Base64.NO_WRAP))
                .putString("iv", Base64.encodeToString(cipher.getIV(), Base64.NO_WRAP)).commit()) {
            throw new IOException("Could not save the GarlicSaves authorization on this phone.");
        }
    }

    static boolean hasAuthorization(Context context) {
        try {
            return !workerKey(context).isEmpty();
        } catch (GeneralSecurityException | IOException | JSONException | IllegalArgumentException error) {
            return false;
        }
    }

    static String workerKey(Context context) throws GeneralSecurityException, IOException, JSONException {
        SharedPreferences preferences = preferences(context);
        String encrypted = preferences.getString("credential", "");
        String iv = preferences.getString("iv", "");
        if (encrypted.isEmpty() || iv.isEmpty()) {
            return "";
        }
        Cipher cipher = Cipher.getInstance(TRANSFORMATION);
        cipher.init(Cipher.DECRYPT_MODE, keyStore().getKey(KEY_ALIAS, null),
                new GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)));
        JSONObject credential = new JSONObject(new String(
                cipher.doFinal(Base64.decode(encrypted, Base64.NO_WRAP)), StandardCharsets.UTF_8));
        return credential.optString("worker_key");
    }

    private static SharedPreferences preferences(Context context) {
        return context.getSharedPreferences("worker_authorization", Context.MODE_PRIVATE);
    }

    private static KeyStore keyStore() throws GeneralSecurityException, IOException {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        return store;
    }

    private static Reply post(String path, JSONObject body) throws IOException, JSONException {
        HttpsURLConnection connection = (HttpsURLConnection) new URL(ORIGIN.resolve(path).toString()).openConnection();
        connection.setInstanceFollowRedirects(false);
        connection.setRequestMethod("POST");
        connection.setConnectTimeout(8000);
        connection.setReadTimeout(8000);
        connection.setRequestProperty("Accept", "application/json");
        connection.setRequestProperty("Content-Type", "application/json");
        byte[] request = body.toString().getBytes(StandardCharsets.UTF_8);
        connection.setDoOutput(true);
        connection.setFixedLengthStreamingMode(request.length);
        try {
            try (OutputStream output = connection.getOutputStream()) {
                output.write(request);
            }
            int status = connection.getResponseCode();
            if (status == 429 || status < 200 || status >= 300) {
                return new Reply(status, new JSONObject());
            }
            try (InputStream input = connection.getInputStream();
                 ByteArrayOutputStream response = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[1024];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (response.size() + count > 8192) {
                        throw new IOException("GarlicSaves returned an oversized response.");
                    }
                    response.write(buffer, 0, count);
                }
                return new Reply(status, new JSONObject(response.toString("UTF-8")));
            }
        } finally {
            connection.disconnect();
        }
    }
}
