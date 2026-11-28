package dev.savelab.android;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.ConnectivityManager;
import android.os.Bundle;
import android.text.InputType;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.IOException;
import java.io.OutputStream;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Collections;
import java.util.List;

public final class TransferDiagnosticsActivity extends Activity {
    private static final int EXPORT = 1;
    private static final int MAX_LOG = 96000;
    private static final String[] TESTS = {
            "1. Socket binding", "2. Active discovery", "3. High command port",
            "4. Data port", "5. Standard account approval"
    };

    private final StringBuilder evidence = new StringBuilder();
    private final Button[] runButtons = new Button[TESTS.length];
    private final TextView[] results = new TextView[TESTS.length];
    private final String[] status = new String[TESTS.length];
    private EditText address;
    private EditText account;
    private TextView logView;
    private TransferOperation active;

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        ScrollView scroll = new ScrollView(this);
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        int inset = (int) (16 * getResources().getDisplayMetrics().density);
        page.setPadding(inset, inset, inset, inset);
        scroll.addView(page);
        setContentView(scroll);

        TextView title = text("PS5 transfer diagnostics", 24);
        page.addView(title);
        page.addView(text("Binding and discovery only for high ports. Run account approval separately from the PS5 home screen.", 14));

        address = new EditText(this);
        address.setHint("PS5 private IPv4 address");
        address.setSingleLine();
        address.setInputType(InputType.TYPE_CLASS_PHONE);
        address.setText("192.168.1.13");
        page.addView(address);

        account = new EditText(this);
        account.setHint("Decimal PSN account ID for test 5");
        account.setSingleLine();
        account.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        account.setSaveEnabled(false);
        page.addView(account);

        for (int i = 0; i < TESTS.length; i++) {
            final int test = i;
            results[i] = text("UNVERIFIED", 14);
            results[i].setAccessibilityLiveRegion(TextView.ACCESSIBILITY_LIVE_REGION_POLITE);
            page.addView(results[i]);
            runButtons[i] = button(page, TESTS[i], () -> start(test));
            setResult(i, "UNVERIFIED");
        }
        button(page, "Stop listeners", this::stop);
        button(page, "Reset results and listeners", this::reset);
        button(page, "Export diagnostic log", this::export);
        page.addView(text("Discovery captures include local IPs and console discovery fields. Share the export only with people you trust.", 13));
        logView = text("", 13);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setTextIsSelectable(true);
        page.addView(logView);

        if (saved != null) {
            address.setText(saved.getString("address", "192.168.1.13"));
            String[] previous = saved.getStringArray("results");
            if (previous != null && previous.length == TESTS.length) {
                for (int i = 0; i < previous.length; i++) {
                    setResult(i, "RUNNING".equals(previous[i]) ? "UNVERIFIED" : previous[i]);
                }
            }
            evidence.append(saved.getString("log", ""));
            logView.setText(evidence.toString());
        }
    }

    private TextView text(String label, int size) {
        TextView view = new TextView(this);
        view.setText(label);
        view.setTextSize(size);
        return view;
    }

    private Button button(LinearLayout page, String label, Runnable action) {
        Button button = new Button(this);
        button.setAllCaps(false);
        button.setText(label);
        button.setOnClickListener(view -> action.run());
        page.addView(button);
        return button;
    }

    private void setResult(int test, String result) {
        status[test] = result;
        results[test].setText(TESTS[test] + "  ·  " + result);
    }

    private void start(int test) {
        if (active != null) {
            return;
        }
        String targetAddress = address.getText().toString().trim();
        String accountId = test == 4 ? account.getText().toString() : "";
        if (test == 4) {
            account.setText("");
        }
        TransferOperation operation = new TransferOperation();
        active = operation;
        setResult(test, "RUNNING");
        setRunButtons(false);
        append(TESTS[test]);
        new Thread(() -> {
            TransferDiagnostics.Result result;
            try {
                operation.begin();
                TransferDiagnostics diagnostic = new TransferDiagnostics(operation,
                        message -> event(operation, message));
                result = execute(test, targetAddress, accountId, operation, diagnostic);
            } catch (Exception error) {
                if (operation.isCanceled()) {
                    result = TransferDiagnostics.Result.UNVERIFIED;
                } else {
                    String reason = test == 4 ? approvalError(error) : error.getClass().getSimpleName()
                            + ": " + error.getMessage();
                    event(operation, reason);
                    result = TransferDiagnostics.Result.FAIL;
                }
            } finally {
                operation.end();
            }
            final TransferDiagnostics.Result outcome = result;
            runOnUiThread(() -> {
                if (active == operation) {
                    active = null;
                    String completed = operation.isCanceled() ? "UNVERIFIED" : outcome.name();
                    setResult(test, completed);
                    append(TESTS[test] + " " + completed);
                    setRunButtons(true);
                }
            });
        }, "savelab-port-test").start();
    }

    private TransferDiagnostics.Result execute(int test, String addressValue, String accountId,
                                               TransferOperation operation, TransferDiagnostics diagnostic)
            throws Exception {
        if (test == 0) {
            return diagnostic.binding();
        }
        InetAddress target = Ps5Discovery.parsePrivateAddress(addressValue);
        TransferDiagnostics.Route route =
                TransferDiagnostics.routeTo(getSystemService(ConnectivityManager.class), target);
        switch (test) {
            case 1: return diagnostic.discovery(route, target);
            case 2: return diagnostic.observe(route, target, false);
            case 3: return diagnostic.observe(route, target, true);
            case 4:
                if (!GarlicAuthorization.hasAuthorization(this)) {
                    event(operation, "Authorize this phone from Home before running test 5.");
                    return TransferDiagnostics.Result.UNVERIFIED;
                }
                long psn = Ps5Browse.parseAccount(accountId);
                Ps5Discovery.Console console;
                try (DatagramSocket socket = new DatagramSocket();
                     TransferOperation.Registration watched = operation.watch(socket)) {
                    route.network.bindSocket(socket);
                    List<Ps5Discovery.Console> found =
                            Ps5Discovery.find(socket, target, Collections.emptyList());
                    if (found.isEmpty() || found.get(0).standby
                            || !"14230000".equalsIgnoreCase(found.get(0).firmware)) {
                        event(operation, "Test 5 requires the selected PS5 awake on firmware 14.23.");
                        return TransferDiagnostics.Result.UNVERIFIED;
                    }
                    console = found.get(0);
                }
                GarlicWorker worker = new GarlicWorker(GarlicAuthorization.workerKey(this), operation);
                Ps5Browse.diagnoseApproval(route.network, console, psn, worker, operation,
                        message -> event(operation, message));
                event(operation, "Standard outbound approval passed. High-port inbound authentication remains unverified.");
                return TransferDiagnostics.Result.PASS;
            default: throw new IllegalArgumentException("Unknown diagnostic test");
        }
    }

    private String approvalError(Exception error) {
        String message = error.getMessage();
        if (message != null && (message.startsWith("PS5 approval returned ")
                || message.startsWith("Enter your decimal PSN account ID.")
                || message.startsWith("Enter a valid nonzero PSN account ID."))) {
            return message;
        }
        return "Standard approval failed (" + error.getClass().getSimpleName()
                + "). Worker and handshake details excluded from the log.";
    }

    private void event(TransferOperation operation, String message) {
        runOnUiThread(() -> {
            if (active == operation && !operation.isCanceled()) {
                append(message);
            }
        });
    }

    private void setRunButtons(boolean enabled) {
        for (Button button : runButtons) {
            button.setEnabled(enabled);
        }
    }

    private void append(String message) {
        evidence.append(Instant.now()).append(' ').append(message).append('\n');
        if (evidence.length() > MAX_LOG) {
            int firstFullLine = evidence.indexOf("\n", evidence.length() - MAX_LOG);
            evidence.delete(0, firstFullLine + 1);
        }
        logView.setText(evidence.toString());
    }

    private void stop() {
        if (active != null) {
            active.cancel();
            append("Stop requested.");
        }
    }

    private void reset() {
        if (active != null) {
            active.cancel();
            active = null;
        }
        for (int i = 0; i < TESTS.length; i++) {
            setResult(i, "UNVERIFIED");
        }
        setRunButtons(true);
        evidence.setLength(0);
        logView.setText("");
        account.setText("");
    }

    private void export() {
        Intent pick = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        pick.addCategory(Intent.CATEGORY_OPENABLE);
        pick.setType("text/plain");
        pick.putExtra(Intent.EXTRA_TITLE, "SaveLab-PS5-port-diagnostics.txt");
        startActivityForResult(pick, EXPORT);
    }

    @Override protected void onActivityResult(int request, int result, Intent response) {
        super.onActivityResult(request, result, response);
        if (request != EXPORT || result != RESULT_OK || response == null || response.getData() == null) {
            return;
        }
        try (OutputStream file = getContentResolver().openOutputStream(response.getData(), "wt")) {
            if (file == null) {
                throw new IOException("No writable document");
            }
            file.write("SaveLab v0.4.1-p0 Android transfer diagnostics\n".getBytes(StandardCharsets.UTF_8));
            for (int i = 0; i < TESTS.length; i++) {
                file.write((TESTS[i] + " " + status[i] + "\n").getBytes(StandardCharsets.UTF_8));
            }
            file.write(evidence.toString().getBytes(StandardCharsets.UTF_8));
            append("Exported diagnostic log.");
        } catch (IOException error) {
            append("Log export failed. Select a writable destination.");
        }
    }

    @Override protected void onSaveInstanceState(Bundle saved) {
        saved.putString("address", address.getText().toString());
        saved.putStringArray("results", status.clone());
        saved.putString("log", evidence.toString());
        super.onSaveInstanceState(saved);
    }

    @Override protected void onDestroy() {
        if (active != null) {
            active.cancel();
            active = null;
        }
        super.onDestroy();
    }
}
