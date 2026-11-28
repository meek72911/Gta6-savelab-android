package dev.savelab.android;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.ConnectivityManager;
import android.net.LinkAddress;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONException;

import java.io.IOException;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.security.GeneralSecurityException;
import java.nio.file.Files;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final int EXPORT_BACKUP = 1;
    private static final int IMPORT_ZIP = 20;
    private static final int BACKGROUND = 0xff060d19;
    private static final int SURFACE = 0xff0c1d31;
    private static final int TEXT = 0xfff1f7ff;
    private static final int MUTED = 0xffa8bdd4;
    private static final int CYAN = 0xff28d6f6;
    private static final int GREEN = 0xff67ed95;
    private static final int AMBER = 0xffffce70;
    private static final int[] NAV_PAGES = {1, 0, 4};
    private static final String[] TABS = {"Saves", "Console", "Settings"};
    private static final NeonArt.Symbol[] NAV_ICONS = {
            NeonArt.Symbol.STACK, NeonArt.Symbol.CONSOLE, NeonArt.Symbol.FILE
    };
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final ExecutorService authorizationExecutor = Executors.newSingleThreadExecutor();
    private EditText host;
    private Button discover;
    private TextView results;
    private TextView consoleBadge;
    private Button authorize;
    private TextView authorizationStatus;
    private EditText account;
    private Button browse;
    private Button download;
    private Button cancelTransfer;
    private TextView browseStatus;
    private Ps5Discovery.Console selectedConsole;
    private Network selectedNetwork;
    private boolean workerAuthorized;
    private boolean transferRunning;
    private TransferOperation activeTransfer;
    private SaveCatalogue.Title selectedTitle;
    private SaveLibrary library;
    private ScrollView scroll;
    private final LinearLayout[] pages = new LinearLayout[5];
    private final Button[] tabs = new Button[TABS.length];
    private final TextView[] importedLabels = new TextView[3];
    private final Button[] importButtons = new Button[3];
    private final SaveLibrary.Imported[] imported = new SaveLibrary.Imported[3];
    private LinearLayout backupRows;
    private TextView libraryStatus;
    private TextView importStatus;
    private TextView reviewStatus;
    private TextView reviewOriginal;
    private TextView reviewStory;
    private final TextView[] reviewChecks = new TextView[4];
    private static final String[] REVIEW_LABELS = {
            "Decoded PSN account", "Title ID and story slot", "Encrypted container header", "Edited and returned content"
    };
    private EditText librarySearch;
    private List<SaveLibrary.Backup> indexedBackups = new ArrayList<>();
    private Button editorExport;
    private EditText reviewSlot;
    private EditText reviewAccount;
    private CheckBox exactReturn;
    private Button verify;
    private Button prepare;
    private LinearLayout sendDetails;
    private Button cancelDecode;
    private TransferOperation activeDecode;
    // Accessed only by the single-thread executor. Job credentials remain in memory.
    private final java.util.Map<String, GarlicWorker.Job> decodeJobs = new java.util.HashMap<>();
    private int tab;
    private File pendingExport;
    private String pendingExportHash;
    private SaveLibrary.Backup selectedBackup;
    private long activeDraft;
    private long pendingImportDraft;
    private long draftLoadRequest;
    private TextView draftStatus;

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        library = new SaveLibrary(this);
        if (state != null && state.getString("pendingExport") != null) {
            pendingExport = new File(state.getString("pendingExport"));
            pendingExportHash = state.getString("pendingExportHash");
        }
        if (state != null) {
            pendingImportDraft = state.getLong("pendingImportDraft");
        }
        LinearLayout root = column();
        root.setBackgroundColor(BACKGROUND);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            root.setPadding(insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                    insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom());
            return insets;
        });
        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(20), dp(4), dp(10), dp(4));
        TextView brand = label("SaveLab", 21, TEXT);
        brand.setTypeface(null, Typeface.BOLD);
        brand.setPadding(0, 0, 0, 0);
        icon(brand, NeonArt.Symbol.STACK, 26, CYAN);
        bar.addView(brand, new LinearLayout.LayoutParams(0, -2, 1));
        Button menu = button("⋮", false);
        menu.setContentDescription("Credits and licenses");
        menu.setTextSize(25);
        menu.setMinWidth(0);
        menu.setBackground(new RippleDrawable(ColorStateList.valueOf(0x334fcde9), null, shape(TEXT, 24)));
        menu.setOnClickListener(view -> showCredits());
        bar.addView(menu, new LinearLayout.LayoutParams(dp(48), dp(48)));
        root.addView(bar);
        scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        LinearLayout content = column();
        scroll.addView(content);
        LinearLayout navigation = new LinearLayout(this);
        navigation.setPadding(dp(10), dp(5), dp(10), dp(4));
        navigation.setBackground(outlined(0xff071522, 0, 0xff304258));
        for (int i = 0; i < pages.length; i++) {
            pages[i] = column();
            pages[i].setPadding(dp(18), dp(14), dp(18), dp(24));
            content.addView(pages[i]);
        }
        for (int i = 0; i < TABS.length; i++) {
            int index = NAV_PAGES[i];
            tabs[i] = button(TABS[i], false);
            tabs[i].setMinWidth(0);
            tabs[i].setTextSize(12);
            tabs[i].setCompoundDrawablePadding(dp(5));
            tabs[i].setPadding(0, dp(8), 0, dp(6));
            tabs[i].setOnClickListener(view -> showTab(index));
            LinearLayout.LayoutParams buttonLayout = new LinearLayout.LayoutParams(0, -2, 1);
            buttonLayout.setMargins(dp(2), 0, dp(2), 0);
            navigation.addView(tabs[i], buttonLayout);
        }
        root.addView(navigation);
        buildConnect(state);
        buildLibrary();
        buildEditor();
        buildReview();
        buildSettings();
        setContentView(root);
        showTab(state == null ? 1 : state.getInt("tab", 1));
        refreshLibrary();
        authorizationExecutor.execute(() -> {
            boolean authorized = GarlicAuthorization.hasAuthorization(this);
            updateAuthorization(authorized ? "This phone is authorized." : "Approve this phone in your browser.",
                    !authorized);
        });
    }

    private void buildConnect(Bundle state) {
        LinearLayout page = pages[0];
        screenHeading(page, "Connect to PS5", "Find and authorize your console to manage story saves.", NeonArt.Symbol.LINK);
        LinearLayout connection = card(page);
        LinearLayout console = new LinearLayout(this);
        console.setGravity(Gravity.CENTER_VERTICAL);
        ImageView consoleIcon = symbol(NeonArt.Symbol.CONSOLE, 51, CYAN);
        console.addView(consoleIcon, new LinearLayout.LayoutParams(dp(60), dp(64)));
        LinearLayout summary = column();
        summary.setPadding(dp(13), 0, 0, 0);
        subheading(summary, "My PS5");
        results = label("Waiting for discovery", 15, MUTED);
        results.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        summary.addView(results);
        consoleBadge = label("Not connected", 13, MUTED);
        pill(consoleBadge, false);
        summary.addView(consoleBadge, new LinearLayout.LayoutParams(-2, -2));
        console.addView(summary, new LinearLayout.LayoutParams(0, -2, 1));
        connection.addView(console);

        LinearLayout content = card(page);

        host = field("PS5 IPv4 address (optional)");
        host.setSingleLine(true);
        host.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        content.addView(host);
        if (state != null) {
            host.setText(state.getString("host", ""));
        }

        discover = button("Discover PS5", false);
        icon(discover, NeonArt.Symbol.LINK, 19, CYAN);
        discover.setOnClickListener(this::discover);
        content.addView(discover);

        authorize = button("Authorize", true);
        icon(authorize, NeonArt.Symbol.LINK, 19, TEXT);
        authorize.setEnabled(false);
        authorize.setOnClickListener(this::authorize);
        content.addView(authorize);
        authorizationStatus = label("", 14, MUTED);
        authorizationStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        content.addView(authorizationStatus);
        content.addView(label("Worker credential protected by Android Keystore", 12, MUTED));

        content = card(page);
        subheading(content, "Your console saves");
        account = field("Your decimal PSN account ID");
        account.setSingleLine(true);
        account.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        account.setSaveEnabled(false);
        content.addView(account);
        TextView disclosure = label("Uses your authorized GarlicSaves worker for the transfer session.", 13, MUTED);
        content.addView(disclosure);
        browse = button("Browse console saves", false);
        browse.setEnabled(false);
        browse.setOnClickListener(view -> transfer(false));
        content.addView(browse);
        download = button("Download GTA VI backup", true);
        download.setEnabled(false);
        download.setOnClickListener(view -> transfer(true));
        content.addView(download);
        cancelTransfer = button("Cancel transfer", false);
        cancelTransfer.setVisibility(View.GONE);
        cancelTransfer.setOnClickListener(view -> {
            if (activeTransfer != null) {
                cancelTransfer.setEnabled(false);
                browseStatus.setText("Canceling transfer…");
                cancelActiveTransfer();
            }
        });
        content.addView(cancelTransfer);
        browseStatus = label("", 14, MUTED);
        browseStatus.setTextIsSelectable(true);
        browseStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        browseStatus.setText("Find your PS5 and authorize this phone to browse.");
        content.addView(browseStatus);
    }

    private void buildLibrary() {
        screenHeading(pages[1], "Saves", "Original PS5 backups and editable copies.", NeonArt.Symbol.STACK);
        librarySearch = field("Search saves by title or ZIP name");
        librarySearch.setSingleLine();
        pages[1].addView(librarySearch);
        librarySearch.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                renderBackups();
            }
            @Override public void afterTextChanged(Editable s) { }
        });
        libraryStatus = label("Loading your backups…", 14, MUTED);
        libraryStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        pages[1].addView(libraryStatus);
        backupRows = column();
        pages[1].addView(backupRows);
    }

    private void buildEditor() {
        LinearLayout page = pages[2];
        screenHeading(page, "Edit a copy", "Decrypt, edit and encrypt with GarlicSaves.", NeonArt.Symbol.EDIT);
        LinearLayout decrypt = card(page);
        subheading(decrypt, "Decrypt the backup");
        decrypt.addView(label("Export a copy, select it in GarlicSaves, and download the decoded ZIP.", 15, MUTED));
        editorExport = button("Export selected backup ZIP…", false);
        editorExport.setEnabled(false);
        editorExport.setOnClickListener(view -> {
            if (selectedBackup != null) {
                exportBackup(selectedBackup.archive, selectedBackup.archive.getName(), selectedBackup.hash);
            }
        });
        decrypt.addView(editorExport);
        Button openDecrypt = button("Open GarlicSaves Decrypt", true);
        openDecrypt.setOnClickListener(view -> openSite("https://garlicsaves.com/decrypt"));
        decrypt.addView(openDecrypt);

        LinearLayout hosted = card(page);
        subheading(hosted, "Edit and encrypt");
        hosted.addView(label("Open the decoded ZIP in the GTA VI editor. Save the edited copy and download the encrypted result.",
                15, MUTED));
        Button editor = button("Open GTA VI editor", true);
        editor.setOnClickListener(view -> openSite("https://garlicsaves.com/gta6"));
        hosted.addView(editor);
        Button encrypt = button("Open GarlicSaves Encrypt", false);
        encrypt.setOnClickListener(view -> openSite("https://garlicsaves.com/encrypt"));
        hosted.addView(encrypt);

        LinearLayout files = card(page);
        subheading(files, "Bring your edited save back");
        draftStatus = label("Choose a GTA VI backup to start.", 13, MUTED);
        files.addView(draftStatus);
        Button drafts = button("Edit attempts…", false);
        drafts.setOnClickListener(view -> showDrafts());
        files.addView(drafts);
        Button earlier = button("Earlier imports…", false);
        earlier.setOnClickListener(view -> showEarlierImports());
        files.addView(earlier);
        files.addView(label("Decrypt the exact encrypted result again with Include sce_sys checked. "
                + "Import the edited decoded ZIP, encrypted result, and fresh decode below.", 15, MUTED));
        Button verifyDecrypt = button("Decrypt encrypted result", false);
        verifyDecrypt.setOnClickListener(view -> openSite("https://garlicsaves.com/decrypt"));
        files.addView(verifyDecrypt);
        String[] actions = {"Import edited decoded ZIP", "Import encrypted result ZIP", "Import freshly decrypted ZIP"};
        for (int i = 0; i < actions.length; i++) {
            final int role = i;
            Button pick = button(actions[i], false);
            pick.setOnClickListener(view -> pickZip(role));
            pick.setEnabled(false);
            importButtons[i] = pick;
            files.addView(pick);
            importedLabels[i] = label("Choose a ZIP from Files", 14, MUTED);
            files.addView(importedLabels[i]);
        }
        importStatus = label("", 14, MUTED);
        importStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        files.addView(importStatus);
        Button review = button("Review changes", true);
        review.setOnClickListener(view -> showTab(3));
        files.addView(review);
    }

    private void buildReview() {
        LinearLayout page = pages[3];
        screenHeading(page, "Review changes", "Check that the edited and re-decoded story files match.", NeonArt.Symbol.FILE);
        LinearLayout card = card(page);
        TextView compareHeading = label("Save and account checks", 21, TEXT);
        compareHeading.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        icon(compareHeading, NeonArt.Symbol.FILE, 25, CYAN);
        card.addView(compareHeading);
        reviewOriginal = label("Select an original from the library.", 15, MUTED);
        card.addView(reviewOriginal);
        reviewStory = label("Story slot · Not selected", 14, MUTED);
        card.addView(reviewStory);
        for (int i = 0; i < REVIEW_LABELS.length; i++) {
            TextView item = label("", 14, MUTED);
            item.setPadding(dp(11), dp(10), dp(11), dp(10));
            item.setBackground(outlined(0xff0b2030, 9, 0xff304258));
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
            params.setMargins(0, dp(4), 0, 0);
            card.addView(item, params);
            reviewChecks[i] = item;
        }
        updateReviewChecks(false);

        LinearLayout setup = card(page);
        sendDetails = column();
        sendDetails.setVisibility(View.GONE);
        prepare = button("Check save files", true);
        prepare.setOnClickListener(view -> prepareSave());
        setup.addView(prepare);
        cancelDecode = button("Stop waiting for GarlicSaves", false);
        cancelDecode.setVisibility(View.GONE);
        cancelDecode.setOnClickListener(view -> {
            TransferOperation operation = activeDecode;
            if (operation != null) {
                cancelDecode.setEnabled(false);
                new Thread(operation::cancel, "savelab-decode-cancel").start();
            }
        });
        setup.addView(cancelDecode);
        setup.addView(sendDetails);
        reviewSlot = field("Story slot, e.g. SARC0000");
        reviewSlot.setSingleLine(true);
        reviewSlot.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        sendDetails.addView(reviewSlot);
        reviewAccount = field("Your decimal PSN account ID");
        reviewAccount.setSingleLine(true);
        reviewAccount.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_VARIATION_PASSWORD);
        reviewAccount.setSaveEnabled(false);
        sendDetails.addView(reviewAccount);
        exactReturn = new CheckBox(this);
        exactReturn.setText("I decrypted the exact encrypted ZIP selected in Editor.");
        exactReturn.setTextColor(TEXT);
        exactReturn.setButtonTintList(ColorStateList.valueOf(CYAN));
        sendDetails.addView(exactReturn);
        verify = button("Continue", true);
        verify.setOnClickListener(view -> verifyRestore());
        sendDetails.addView(verify);
        reviewStatus = label("", 14, MUTED);
        reviewStatus.setVisibility(View.GONE);
        reviewStatus.setTextIsSelectable(true);
        reviewStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        setup.addView(reviewStatus);
        reviewSlot.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                String slot = s.toString().trim().toUpperCase(java.util.Locale.ROOT);
                reviewStory.setText("Story slot · " + (slot.isEmpty() ? "Not selected" : slot));
                updateReviewChecks(false);
                setReviewStatus("", MUTED);
            }
            @Override public void afterTextChanged(Editable editable) { }
        });
        exactReturn.setOnCheckedChangeListener((view, checked) -> {
            updateReviewChecks(false);
            setReviewStatus("", MUTED);
        });
    }

    private void prepareSave() {
        SaveLibrary.Imported encrypted = imported[SaveLibrary.ENCRYPTED];
        SaveLibrary.Imported returned = imported[SaveLibrary.RETURNED];
        if (selectedBackup == null || imported[SaveLibrary.EDITED] == null || encrypted == null) {
            setReviewStatus("Add the edited decoded ZIP and encrypted result in Edit a copy.", AMBER);
            return;
        }
        if (returned != null && encrypted.hash.equals(returned.encryptedSource)) {
            showSendDetails(true);
            return;
        }
        AlertDialog.Builder confirm = new AlertDialog.Builder(this).setTitle("Check this encrypted ZIP")
                .setMessage("Send " + encrypted.name + " to GarlicSaves to get a fresh decode. "
                        + "SaveLab can then link the returned files to this exact ZIP.")
                .setPositiveButton("Get fresh decode", (dialog, which) -> requestFreshDecode(encrypted))
                .setNegativeButton("Cancel", null);
        if (returned != null) {
            confirm.setNeutralButton("Compare manually", (dialog, which) -> showSendDetails(false));
        } else {
            confirm.setNeutralButton("Import a decode", (dialog, which) -> showTab(2));
        }
        confirm.show();
    }

    private void showSendDetails(boolean linked) {
        exactReturn.setVisibility(linked ? View.GONE : View.VISIBLE);
        exactReturn.setChecked(linked);
        sendDetails.setVisibility(View.VISIBLE);
        sendDetails.post(() -> reveal(sendDetails));
    }

    private void requestFreshDecode(SaveLibrary.Imported encrypted) {
        if (activeDraft == 0 || activeDecode != null) {
            return;
        }
        long draft = activeDraft;
        TransferOperation operation = new TransferOperation();
        activeDecode = operation;
        prepare.setEnabled(false);
        cancelDecode.setEnabled(true);
        cancelDecode.setVisibility(View.VISIBLE);
        setReviewStatus("Waiting for GarlicSaves to decrypt the selected ZIP…", MUTED);
        executor.execute(() -> {
            File result = null;
            SaveLibrary.Imported[] files = null;
            String outcome = "";
            try {
                operation.begin();
                result = File.createTempFile("garlic-decode-", ".zip", getCacheDir());
                GarlicWorker worker = new GarlicWorker(GarlicAuthorization.workerKey(this), operation);
                GarlicWorker.Job job = decodeJobs.get(encrypted.hash);
                if (job == null) {
                    job = worker.submitDecode(encrypted);
                    decodeJobs.put(encrypted.hash, job);
                }
                worker.finishDecode(job, result);
                operation.check();
                library.saveWorkerDecode(result, draft, encrypted);
                decodeJobs.remove(encrypted.hash);
                files = library.files(draft);
            } catch (GarlicWorker.FinishedWithoutResult error) {
                decodeJobs.remove(encrypted.hash);
                outcome = error.getMessage();
            } catch (IOException error) {
                outcome = error.getMessage() == null ? "Could not get the fresh decode." : error.getMessage();
            } catch (GeneralSecurityException | JSONException | android.database.sqlite.SQLiteException error) {
                outcome = "Could not authorize or save the GarlicSaves decode.";
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                outcome = "Stopped waiting for GarlicSaves.";
            } finally {
                operation.end();
                if (result != null) {
                    result.delete();
                }
            }
            String message = operation.isCanceled() ? "Stopped waiting for GarlicSaves." : outcome;
            SaveLibrary.Imported[] received = files;
            runOnUiThread(() -> {
                if (isDestroyed()) {
                    return;
                }
                activeDecode = null;
                prepare.setEnabled(true);
                cancelDecode.setVisibility(View.GONE);
                if (activeDraft != draft) {
                    return;
                }
                if (received == null) {
                    setReviewStatus(message, AMBER);
                } else {
                    applyImported(received);
                    SaveLibrary.Imported current = received[SaveLibrary.ENCRYPTED];
                    SaveLibrary.Imported decoded = received[SaveLibrary.RETURNED];
                    if (current == null || decoded == null || !current.hash.equals(decoded.encryptedSource)) {
                        setReviewStatus("The selected files changed. Prepare the new encrypted ZIP.", AMBER);
                    } else {
                        showSendDetails(true);
                        setReviewStatus("Fresh decode linked to the encrypted ZIP. Continue with the story slot and account.", GREEN);
                    }
                }
            });
        });
    }

    private void updateReviewChecks(boolean passed) {
        for (int i = 0; i < REVIEW_LABELS.length; i++) {
            TextView item = reviewChecks[i];
            item.setText(REVIEW_LABELS[i] + (passed ? " · Checked" : " · Pending"));
            item.setTextColor(passed ? TEXT : MUTED);
            icon(item, passed ? NeonArt.Symbol.CHECK : NeonArt.Symbol.PENDING, 17,
                    passed ? GREEN : 0xff59788e);
        }
    }

    private void refreshLibrary() {
        executor.execute(() -> {
            try {
                List<SaveLibrary.Backup> backups = library.backups();
                runOnUiThread(() -> {
                    if (isDestroyed()) {
                        return;
                    }
                    showBackups(backups);
                });
            } catch (IOException | android.database.sqlite.SQLiteException error) {
                runOnUiThread(() -> {
                    if (!isDestroyed()) {
                        libraryStatus.setText(error instanceof IOException
                                ? error.getMessage() : "Could not read the local save library.");
                        libraryStatus.setVisibility(View.VISIBLE);
                    }
                });
            }
        });
    }

    private void showBackups(List<SaveLibrary.Backup> backups) {
        indexedBackups = backups;
        if (selectedBackup == null && !backups.isEmpty()) {
            String savedFolder = getPreferences(MODE_PRIVATE).getString("backupFolder", "");
            SaveLibrary.Backup remembered = null;
            for (SaveLibrary.Backup backup : backups) {
                if ("PPSA01547".equals(backup.title)
                        && (remembered == null || backup.folder().equals(savedFolder))) {
                    remembered = backup;
                }
            }
            if (remembered != null) {
                setReviewBackup(remembered);
            }
        }
        renderBackups();
    }

    private void renderBackups() {
        backupRows.removeAllViews();
        String query = librarySearch.getText().toString().trim().toLowerCase(java.util.Locale.ROOT);
        List<SaveLibrary.Backup> backups = new ArrayList<>();
        for (SaveLibrary.Backup backup : indexedBackups) {
            String name = "PPSA01547".equals(backup.title) ? "Grand Theft Auto VI GTA VI GTA 6" : "";
            String searchable = (name + " " + backup.title + " " + backup.archive.getName())
                    .toLowerCase(java.util.Locale.ROOT);
            if (searchable.contains(query)) {
                backups.add(backup);
            }
        }
        libraryStatus.setVisibility(backups.isEmpty() ? View.VISIBLE : View.GONE);
        if (indexedBackups.isEmpty()) {
            libraryStatus.setText("No backups yet.");
            Button openConsole = button("Open Console", true);
            openConsole.setOnClickListener(view -> showTab(0));
            backupRows.addView(openConsole);
            return;
        }
        if (backups.isEmpty()) {
            libraryStatus.setText("No saves match your search.");
            return;
        }
        DateFormat date = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT);
        for (SaveLibrary.Backup backup : backups) {
            String timestamp = date.format(new Date(backup.date));
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(12), dp(10), dp(10), dp(8));
            row.setMinimumHeight(dp(56));
            row.setBackground(new RippleDrawable(ColorStateList.valueOf(0x3043d7f5),
                    outlined(0xff0a1d2e, 10, 0xff304258), null));
            row.setContentDescription(backup.archive.getName() + ", " + timestamp + ", verified");
            row.setOnClickListener(view -> showBackupDetails(backup, timestamp));
            row.addView(symbol(NeonArt.Symbol.FILE, 22, CYAN), new LinearLayout.LayoutParams(dp(22), dp(24)));
            LinearLayout copy = column();
            copy.setPadding(dp(10), 0, dp(6), 0);
            String title = "PPSA01547".equals(backup.title) ? "Grand Theft Auto VI" : backup.title;
            copy.addView(label(title, 16, TEXT));
            copy.addView(label(backup.archive.getName(), 13, MUTED));
            copy.addView(label(timestamp, 12, MUTED));
            row.addView(copy, new LinearLayout.LayoutParams(0, -2, 1));
            TextView badge = label("Verified", 12, GREEN);
            pill(badge, true);
            row.addView(badge);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
            params.setMargins(0, dp(7), 0, 0);
            backupRows.addView(row, params);
        }
    }

    private void editBackup(SaveLibrary.Backup backup) {
        setReviewBackup(backup);
        showTab(2);
    }

    private void showBackupDetails(SaveLibrary.Backup backup, String timestamp) {
        AlertDialog.Builder details = new AlertDialog.Builder(this).setTitle(
                        "PPSA01547".equals(backup.title) ? "GTA VI original backup" : backup.title + " original backup")
                .setMessage(timestamp + "\n" + backup.containers + " encrypted containers\n\nSHA-256\n" + backup.hash)
                .setNeutralButton("Export ZIP", (dialog, which) -> exportBackup(backup.archive, backup.archive.getName(), backup.hash))
                .setNegativeButton("Close", null);
        if ("PPSA01547".equals(backup.title)) {
            details.setPositiveButton("Edit a copy", (dialog, which) -> editBackup(backup));
        }
        details.show();
    }

    private void setReviewBackup(SaveLibrary.Backup backup) {
        if (selectedBackup != null && selectedBackup.folder().equals(backup.folder()) && activeDraft != 0) {
            return;
        }
        long preferred = backup.folder().equals(getPreferences(MODE_PRIVATE).getString("backupFolder", ""))
                ? getPreferences(MODE_PRIVATE).getLong("draft", 0) : 0;
        selectedBackup = backup;
        editorExport.setEnabled(true);
        reviewOriginal.setText("GTA VI original backup · " + backup.containers + " containers saved");
        loadDraft(backup, preferred, false);
    }

    private void loadDraft(SaveLibrary.Backup backup, long preferred, boolean create) {
        long request = ++draftLoadRequest;
        activeDraft = 0;
        sendDetails.setVisibility(View.GONE);
        exactReturn.setChecked(false);
        for (int i = 0; i < imported.length; i++) {
            showImported(i, null);
        }
        updateImportButtons();
        draftStatus.setText("Opening files for this backup…");
        updateReviewChecks(false);
        setReviewStatus("", MUTED);
        executor.execute(() -> {
            try {
                long id = 0;
                if (create) {
                    id = library.newDraft(backup);
                } else if (preferred != 0) {
                    for (long found : library.drafts(backup)) {
                        if (found == preferred) {
                            id = found;
                            break;
                        }
                    }
                }
                long loaded = id == 0 ? library.draft(backup) : id;
                SaveLibrary.Imported[] files = library.files(loaded);
                runOnUiThread(() -> {
                    if (!isDestroyed() && selectedBackup == backup && draftLoadRequest == request) {
                        activeDraft = loaded;
                        getPreferences(MODE_PRIVATE).edit().putString("backupFolder", backup.folder())
                                .putLong("draft", loaded).apply();
                        draftStatus.setText("Editing backup from " + DateFormat.getDateInstance().format(new Date(backup.date)));
                        applyImported(files);
                    }
                });
            } catch (android.database.sqlite.SQLiteException error) {
                runOnUiThread(() -> {
                    if (!isDestroyed() && selectedBackup == backup && draftLoadRequest == request) {
                        draftStatus.setText("Could not open the files for this backup.");
                    }
                });
            }
        });
    }

    private void showDrafts() {
        SaveLibrary.Backup backup = selectedBackup;
        if (backup == null) {
            showTab(1);
            return;
        }
        executor.execute(() -> {
            long[] ids = library.drafts(backup);
            runOnUiThread(() -> {
                if (!isDestroyed() && selectedBackup == backup) {
                    String[] options = new String[ids.length + 1];
                    options[0] = "Start new edit";
                    for (int i = 0; i < ids.length; i++) {
                        options[i + 1] = "Edit attempt " + (ids.length - i)
                                + (ids[i] == activeDraft ? " · Current" : "");
                    }
                    new AlertDialog.Builder(this).setTitle("Edits for this backup").setItems(options,
                            (dialog, index) -> loadDraft(backup, index == 0 ? 0 : ids[index - 1], index == 0))
                            .setNegativeButton("Close", null).show();
                }
            });
        });
    }

    private void showEarlierImports() {
        executor.execute(() -> {
            List<SaveLibrary.Imported> files = library.earlierImports();
            runOnUiThread(() -> {
                if (isDestroyed()) {
                    return;
                }
                if (files.isEmpty()) {
                    importStatus.setText("No imports from the older library.");
                    return;
                }
                String[] names = new String[files.size()];
                for (int i = 0; i < names.length; i++) {
                    names[i] = files.get(i).name;
                }
                new AlertDialog.Builder(this).setTitle("Export an earlier ZIP").setItems(names,
                        (dialog, index) -> exportBackup(files.get(index).archive, files.get(index).name, files.get(index).hash))
                        .setNegativeButton("Close", null).show();
            });
        });
    }

    private void pickZip(int role) {
        if (activeDraft == 0 || (role > 0 && imported[role - 1] == null)) {
            importStatus.setText("Choose a backup and add the preceding file first.");
            return;
        }
        pendingImportDraft = activeDraft;
        Intent picker = new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        try {
            startActivityForResult(picker, IMPORT_ZIP + role);
        } catch (ActivityNotFoundException error) {
            pendingImportDraft = 0;
            importStatus.setText("No Android file picker is available.");
        }
    }

    private void importZip(Uri source, int role, long draft) {
        importStatus.setText("Importing a separate copy…");
        executor.execute(() -> {
            try {
                library.importZip(source, role, draft);
                SaveLibrary.Imported[] files = library.files(draft);
                runOnUiThread(() -> {
                    if (!isDestroyed() && activeDraft == draft) {
                        applyImported(files);
                        sendDetails.setVisibility(View.GONE);
                        exactReturn.setChecked(false);
                        updateReviewChecks(false);
                        setReviewStatus("", MUTED);
                        importStatus.setText("ZIP copied to SaveLab.");
                    }
                });
            } catch (IOException | SecurityException | android.database.sqlite.SQLiteException error) {
                runOnUiThread(() -> {
                    if (!isDestroyed()) {
                        importStatus.setText(error instanceof IOException
                                ? error.getMessage() : "Could not import this ZIP.");
                    }
                });
            }
        });
    }

    private void showImported(int role, SaveLibrary.Imported item) {
        imported[role] = item;
        importedLabels[role].setText(item == null ? "Choose a ZIP from Files" : item.name);
    }

    private void applyImported(SaveLibrary.Imported[] files) {
        for (int i = 0; i < files.length; i++) {
            showImported(i, files[i]);
        }
        updateImportButtons();
    }

    private void updateImportButtons() {
        for (int role = 0; role < importButtons.length; role++) {
            importButtons[role].setEnabled(activeDraft != 0 && (role == 0 || imported[role - 1] != null));
        }
    }

    private void verifyRestore() {
        SaveLibrary.Backup original = selectedBackup;
        SaveLibrary.Imported edited = imported[SaveLibrary.EDITED];
        SaveLibrary.Imported encrypted = imported[SaveLibrary.ENCRYPTED];
        SaveLibrary.Imported returned = imported[SaveLibrary.RETURNED];
        if (original == null || edited == null || encrypted == null || returned == null) {
            setReviewStatus("Select an original backup and import all three ZIPs in Editor.", AMBER);
            return;
        }
        if (!exactReturn.isChecked()) {
            setReviewStatus("Confirm you decrypted the exact encrypted ZIP first.", AMBER);
            return;
        }
        boolean linked = encrypted.hash.equals(returned.encryptedSource);
        String slot = reviewSlot.getText().toString().trim().toUpperCase(java.util.Locale.ROOT);
        long owner;
        try {
            owner = Ps5Browse.parseAccount(reviewAccount.getText().toString().trim());
        } catch (IOException error) {
            setReviewStatus(error.getMessage(), AMBER);
            return;
        }
        reviewAccount.setText("");
        verify.setEnabled(false);
        setReviewStatus("Checking account, slot and saved hashes…", MUTED);
        updateReviewChecks(false);
        executor.execute(() -> {
            String outcome;
            boolean passed = false;
            try {
                outcome = RestoreReview.check(original, edited, encrypted, returned, slot, owner);
                outcome += linked ? "\n\nGarlicSaves returned this decode for the selected encrypted ZIP."
                        : "\n\nManual comparison. SaveLab could not independently confirm which encrypted ZIP produced the return.";
                passed = true;
            } catch (IOException error) {
                outcome = error.getMessage() == null ? "File verification did not complete." : error.getMessage();
            }
            String message = outcome;
            boolean verified = passed;
            runOnUiThread(() -> {
                if (!isDestroyed()) {
                    boolean sameSelection = selectedBackup == original && imported[SaveLibrary.EDITED] == edited
                            && imported[SaveLibrary.ENCRYPTED] == encrypted && imported[SaveLibrary.RETURNED] == returned
                            && exactReturn.isChecked()
                            && reviewSlot.getText().toString().trim().equalsIgnoreCase(slot);
                    updateReviewChecks(sameSelection && verified);
                    if (sameSelection && verified && linked && !original.ownerHash.isEmpty() && tab == 3) {
                        new AlertDialog.Builder(this).setTitle("Save files verified")
                                .setMessage(message)
                                .setPositiveButton("Export checked ZIP", (dialog, which) ->
                                        exportBackup(encrypted.archive, encrypted.name, encrypted.hash))
                                .setNegativeButton("Close", null)
                                .show();
                    }
                    setReviewStatus(sameSelection ? message : "The selection changed. Prepare the save again.",
                            sameSelection && verified && linked && !original.ownerHash.isEmpty() ? GREEN : AMBER);
                    verify.setEnabled(true);
                }
            });
        });
    }

    private void setReviewStatus(String message, int color) {
        reviewStatus.setTextColor(color);
        reviewStatus.setText(message);
        reviewStatus.setVisibility(message.isEmpty() ? View.GONE : View.VISIBLE);
        if (!message.isEmpty() && tab == 3) {
            reviewStatus.post(() -> reveal(reviewStatus));
        }
    }

    private static void reveal(View view) {
        view.requestRectangleOnScreen(new Rect(0, 0, view.getWidth(), view.getHeight()), true);
    }

    private void openSite(String url) {
        Bundle customTab = new Bundle();
        customTab.putBinder("android.support.customtabs.extra.SESSION", null);
        Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url)).putExtras(customTab)
                .putExtra("android.support.customtabs.extra.TITLE_VISIBILITY", 1);
        try {
            startActivity(intent);
        } catch (ActivityNotFoundException error) {
            new AlertDialog.Builder(this).setMessage("Install a browser to open this link.")
                    .setPositiveButton("Close", null).show();
        }
    }

    private void buildSettings() {
        LinearLayout page = pages[4];
        screenHeading(page, "Settings", "Service information and source references.", NeonArt.Symbol.FILE);
        Button credits = button("Credits & licenses", false);
        credits.setOnClickListener(view -> showCredits());
        page.addView(credits);
        Button reference = button("GarlicTransfer release notes", false);
        reference.setOnClickListener(view ->
                openSite("https://github.com/earthonion/GarlicTransfer/releases/tag/v0.4.8"));
        page.addView(reference);
    }

    private void showCredits() {
        new AlertDialog.Builder(this).setTitle("Credits & licenses")
                .setMessage("SaveLab Android is GPL-3.0.\n\nGarlicTransfer by earthonion and contributors "
                        + "provides the transfer workflow. The hosted GTA VI editor and worker service are provided "
                        + "by GarlicSaves. Its credits include earthonion, c0w-ar for PS5 save research, "
                        + "hzh for HTOS, Team-Alua for cecie.nim, and m2k7m for contributions.")
                .setPositiveButton("Close", null)
                .setNeutralButton("GarlicSaves credits", (dialog, which) -> openSite("https://garlicsaves.com/about"))
                .setNegativeButton("Transfer source", (dialog, which) ->
                        openSite("https://github.com/earthonion/GarlicTransfer/tree/v0.4.0"))
                .show();
    }

    private void showTab(int index) {
        tab = Math.max(0, Math.min(pages.length - 1, index));
        int active = tab == 2 || tab == 3 ? 1 : tab;
        for (int i = 0; i < pages.length; i++) {
            pages[i].setVisibility(i == tab ? View.VISIBLE : View.GONE);
        }
        for (int i = 0; i < tabs.length; i++) {
            Button button = tabs[i];
            boolean selected = NAV_PAGES[i] == active;
            int color = selected ? CYAN : MUTED;
            button.setSelected(selected);
            button.setTextColor(color);
            button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x2a4acde2),
                    shape(selected ? 0xff10415a : 0x00000000, 12), null));
            button.setCompoundDrawablesWithIntrinsicBounds(null, NeonArt.icon(NAV_ICONS[i], dp(21), color),
                    null, null);
        }
        scroll.scrollTo(0, 0);
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout card(LinearLayout parent) {
        LinearLayout card = column();
        card.setPadding(dp(15), dp(14), dp(15), dp(14));
        card.setBackground(outlined(SURFACE, 10, 0xff304258));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.setMargins(0, 0, 0, dp(14));
        parent.addView(card, params);
        return card;
    }

    private TextView label(String value, int size, int color) {
        TextView label = new TextView(this);
        label.setText(value);
        label.setTextSize(size);
        label.setTextColor(color);
        label.setPadding(0, 0, 0, dp(6));
        return label;
    }

    private void screenHeading(LinearLayout page, String title, String description, NeonArt.Symbol glyph) {
        TextView heading = label(title, 29, TEXT);
        heading.setTypeface(null, Typeface.BOLD);
        heading.setAccessibilityHeading(true);
        icon(heading, glyph, 28, CYAN);
        page.addView(heading);
        TextView intro = label(description, 16, MUTED);
        intro.setPadding(0, 0, 0, dp(18));
        page.addView(intro);
    }

    private void subheading(LinearLayout page, String title) {
        TextView header = label(title, 21, TEXT);
        header.setTypeface(null, Typeface.BOLD);
        header.setAccessibilityHeading(true);
        page.addView(header);
    }

    private GradientDrawable shape(int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    private GradientDrawable outlined(int color, int radius, int stroke) {
        GradientDrawable background = shape(color, radius);
        background.setStroke(dp(1), stroke);
        return background;
    }

    private void icon(TextView view, NeonArt.Symbol glyph, int size, int tint) {
        view.setCompoundDrawablesRelativeWithIntrinsicBounds(NeonArt.icon(glyph, dp(size), tint),
                null, null, null);
        view.setCompoundDrawablePadding(dp(8));
    }

    private ImageView symbol(NeonArt.Symbol glyph, int size, int tint) {
        ImageView view = new ImageView(this);
        view.setImageDrawable(NeonArt.icon(glyph, dp(size), tint));
        view.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return view;
    }

    private void pill(TextView view, boolean confirmed) {
        view.setTextColor(confirmed ? GREEN : MUTED);
        view.setPadding(dp(9), dp(4), dp(9), dp(4));
        view.setBackground(shape(confirmed ? 0xff103b32 : 0xff1b3146, 18));
    }

    private EditText field(String hint) {
        EditText edit = new EditText(this);
        edit.setHint(hint);
        edit.setHintTextColor(MUTED);
        edit.setTextColor(TEXT);
        edit.setTextSize(15);
        edit.setMinHeight(dp(48));
        edit.setPadding(dp(12), dp(9), dp(12), dp(9));
        edit.setBackground(outlined(0xff0a2032, 10, 0xff47627c));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.setMargins(0, dp(5), 0, dp(5));
        edit.setLayoutParams(params);
        return edit;
    }

    private Button button(String label, boolean primary) {
        Button button = new Button(this);
        button.setText(label);
        button.setAllCaps(false);
        button.setLetterSpacing(0);
        button.setMinHeight(dp(48));
        button.setPadding(dp(10), dp(6), dp(10), dp(6));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.setMargins(0, dp(6), 0, dp(6));
        button.setLayoutParams(params);
        styleButton(button, primary);
        return button;
    }

    private void styleButton(Button button, boolean primary) {
        button.setTextColor(new ColorStateList(new int[][]{new int[]{-android.R.attr.state_enabled}, new int[0]},
                new int[]{0xff7d9bb3, TEXT}));
        button.setBackgroundTintList(null);
        StateListDrawable background = new StateListDrawable();
        background.addState(new int[]{-android.R.attr.state_enabled},
                outlined(0xff0c2032, 10, 0xff304258));
        background.addState(new int[0],
                outlined(primary ? 0xff006f78 : 0xff0b2136,
                        10, primary ? 0xff47969b : 0xff47627c));
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(0x22000000), background, null));
    }

    private void authorize(View view) {
        authorize.setEnabled(false);
        authorizationStatus.setText("Requesting a GarlicSaves approval code…");
        authorizationExecutor.execute(() -> {
            try {
                GarlicAuthorization.Pending pending = GarlicAuthorization.begin();
                runOnUiThread(() -> {
                    if (isDestroyed()) {
                        return;
                    }
                    authorizationStatus.setText("Match code " + pending.userCode
                            + " in GarlicSaves, then return to SaveLab.");
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(pending.verificationUri.toString())));
                    } catch (ActivityNotFoundException error) {
                        authorizationStatus.setText("Open a browser on this phone to approve the request.");
                    }
                });
                GarlicAuthorization.save(this, GarlicAuthorization.awaitApproval(pending));
                updateAuthorization("This phone is authorized.", false);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
            } catch (IOException error) {
                updateAuthorization(error.getMessage(), true);
            } catch (JSONException | IllegalArgumentException | GeneralSecurityException error) {
                updateAuthorization("Could not complete GarlicSaves authorization. Try again.", true);
            }
        });
    }

    private void updateAuthorization(String message, boolean canAuthorize) {
        runOnUiThread(() -> {
            if (!isDestroyed()) {
                authorizationStatus.setText(message);
                authorize.setEnabled(canAuthorize);
                workerAuthorized = !canAuthorize && message.equals("This phone is authorized.");
                authorize.setVisibility(workerAuthorized ? View.GONE : View.VISIBLE);
                authorizationStatus.setTextColor(workerAuthorized ? GREEN : MUTED);
                if (workerAuthorized) {
                    icon(authorizationStatus, NeonArt.Symbol.CHECK, 17, GREEN);
                }
                updateTransferButtons();
            }
        });
    }

    private void discover(View view) {
        String address = host.getText().toString().trim();
        discover.setEnabled(false);
        selectedConsole = null;
        selectedTitle = null;
        download.setText("Download GTA VI backup");
        updateTransferButtons();
        results.setText("Searching the home network…");
        consoleBadge.setText("Searching");
        pill(consoleBadge, false);
        executor.execute(() -> {
            String message;
            List<Ps5Discovery.Console> found = java.util.Collections.emptyList();
            try {
                InetAddress target = address.isEmpty() ? null : Ps5Discovery.parsePrivateAddress(address);
                found = new ArrayList<>();
                List<Ps5Discovery.Console> replies = findOnLocalNetwork(target);
                for (Ps5Discovery.Console console : replies) {
                    if (!"GarlicTransfer".equalsIgnoreCase(console.name.trim())) {
                        found.add(console);
                    }
                }
                message = found.isEmpty() && !replies.isEmpty()
                        ? "GarlicTransfer on the PC replied. Enter your PS5's own IPv4 address."
                        : formatResults(found);
            } catch (IOException | SecurityException error) {
                message = error.getLocalizedMessage();
                if (message == null || message.isEmpty()) {
                    message = "Could not use the local network.";
                }
            }
            String status = message;
            List<Ps5Discovery.Console> candidates = found;
            runOnUiThread(() -> {
                if (!isDestroyed()) {
                    results.setText(status);
                    consoleBadge.setText("Not connected");
                    pill(consoleBadge, false);
                    discover.setEnabled(true);
                    updateTransferButtons();
                    if (!address.isEmpty() && candidates.size() == 1) {
                        selectConsole(candidates.get(0));
                    } else if (!candidates.isEmpty()) {
                        String[] options = new String[candidates.size()];
                        for (int i = 0; i < options.length; i++) {
                            Ps5Discovery.Console item = candidates.get(i);
                            options[i] = item.name + " · " + item.address.getHostAddress();
                        }
                        new AlertDialog.Builder(this).setTitle("Choose your PS5").setItems(options,
                                (dialog, index) -> selectConsole(candidates.get(index)))
                                .setNegativeButton("Cancel", null).show();
                    }
                }
            });
        });
    }

    private void selectConsole(Ps5Discovery.Console console) {
        selectedConsole = console;
        results.setText(console.name + "\n" + console.address.getHostAddress()
                + "\nFirmware " + console.displayFirmware());
        consoleBadge.setText(console.standby ? "Standby" : "Responding");
        pill(consoleBadge, !console.standby);
        updateTransferButtons();
    }

    private List<Ps5Discovery.Console> findOnLocalNetwork(InetAddress target) throws IOException {
        ConnectivityManager connectivity = getSystemService(ConnectivityManager.class);
        for (Network network : connectivity.getAllNetworks()) {
            NetworkCapabilities capabilities = connectivity.getNetworkCapabilities(network);
            LinkProperties link = connectivity.getLinkProperties(network);
            if (capabilities == null || link == null
                    || !(capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    || capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))) {
                continue;
            }
            List<InetAddress> broadcasts = new ArrayList<>();
            for (LinkAddress address : link.getLinkAddresses()) {
                if (address.getAddress() instanceof Inet4Address
                        && address.getAddress().isSiteLocalAddress() && address.getPrefixLength() < 31) {
                    broadcasts.add(Ps5Discovery.broadcastAddress(
                            (Inet4Address) address.getAddress(), address.getPrefixLength()));
                }
            }
            if (target == null && broadcasts.isEmpty()) {
                continue;
            }
            try (DatagramSocket socket = new DatagramSocket()) {
                network.bindSocket(socket);
                selectedNetwork = network;
                return Ps5Discovery.find(socket, target, broadcasts);
            }
        }
        throw new IOException("Connect to a home Wi-Fi network with a private IPv4 address.");
    }

    private void updateTransferButtons() {
        boolean ready = workerAuthorized && selectedConsole != null && !selectedConsole.standby && !transferRunning;
        browse.setEnabled(ready);
        download.setEnabled(ready);
    }

    private void transfer(boolean shouldDownload) {
        Ps5Discovery.Console target = selectedConsole;
        Network network = selectedNetwork;
        String hostOverride = host.getText().toString().trim();
        if (target == null || (hostOverride.length() > 0
                && !hostOverride.equals(target.address.getHostAddress()))) {
            browseStatus.setText("Find your PS5 at the selected address first.");
            return;
        }
        long owner;
        try {
            owner = Ps5Browse.parseAccount(account.getText().toString().trim());
        } catch (IOException error) {
            browseStatus.setText(error.getMessage());
            return;
        }
        SaveCatalogue.Title requested = selectedTitle;
        String title = requested == null ? "PPSA01547" : requested.id;
        transferRunning = true;
        TransferOperation operation = new TransferOperation();
        activeTransfer = operation;
        discover.setEnabled(false);
        cancelTransfer.setEnabled(true);
        cancelTransfer.setVisibility(View.VISIBLE);
        updateTransferButtons();
        browseStatus.setText("Checking the selected PS5…");
        executor.execute(() -> {
            String outcome;
            File saved = null;
            List<SaveCatalogue.Title> games = java.util.Collections.emptyList();
            try {
                operation.begin();
                GarlicWorker worker = new GarlicWorker(GarlicAuthorization.workerKey(this), operation);
                if (shouldDownload) {
                    SaveBackup.Result backup = Ps5Browse.downloadSave(network, target, owner, worker,
                            getCacheDir(), getFilesDir(), title, operation,
                            message -> showTransferStatus(operation, message));
                    saved = backup.file;
                    outcome = title + " original backup saved and verified\n" + backup.containers
                            + " encrypted containers · " + backup.bytes + " bytes\nSHA-256 " + backup.sha256;
                } else {
                    byte[] metadata = Ps5Browse.readCatalogue(network, target, owner, worker,
                            operation, message -> showTransferStatus(operation, message));
                    games = SaveCatalogue.list(getCacheDir(), metadata, owner);
                    outcome = games.isEmpty() ? "The account has no listed PS4 or PS5 saves."
                            : games.size() + " save titles for your account";
                }
            } catch (java.net.SocketTimeoutException error) {
                outcome = "The PS5 did not respond before the transfer timed out.";
            } catch (java.io.EOFException error) {
                outcome = "The PS5 closed the transfer channel before the response completed.";
            } catch (IOException error) {
                outcome = error.getMessage() == null ? "The save browse stopped." : error.getMessage();
            } catch (GeneralSecurityException | JSONException | IllegalArgumentException error) {
                outcome = "Could not validate the encrypted transfer session.";
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                outcome = "Save browse canceled.";
            } finally {
                operation.end();
            }
            String message = operation.isCanceled() && saved == null ? "Transfer canceled." : outcome;
            File verified = saved;
            List<SaveCatalogue.Title> titles = games;
            runOnUiThread(() -> {
                if (!isDestroyed()) {
                    activeTransfer = null;
                    transferRunning = false;
                    cancelTransfer.setVisibility(View.GONE);
                    if (verified != null) {
                        refreshLibrary();
                    }
                    browseStatus.setText(message);
                    discover.setEnabled(true);
                    updateTransferButtons();
                    if (!operation.isCanceled() && !titles.isEmpty()) {
                        showSaveTitles(titles);
                    }
                }
            });
        });
    }

    private void showSaveTitles(List<SaveCatalogue.Title> titles) {
        String[] names = new String[titles.size()];
        for (int i = 0; i < names.length; i++) {
            SaveCatalogue.Title title = titles.get(i);
            names[i] = title.label + (title.id.startsWith("CUSA") ? " · PS4" : "");
        }
        new AlertDialog.Builder(this).setTitle("Choose a save")
                .setItems(names, (dialog, which) -> {
                    SaveCatalogue.Title title = titles.get(which);
                    if (!title.id.startsWith("PPSA")) {
                        browseStatus.setText("PS4 saves can be browsed. Downloads currently support PS5 saves.");
                        return;
                    }
                    selectedTitle = title;
                    download.setText("PPSA01547".equals(title.id) ? "Download GTA VI backup"
                            : "Download " + title.id + " backup");
                    browseStatus.setText("Selected: " + title.label);
                }).setNegativeButton("Close", null).show();
    }

    private void cancelActiveTransfer() {
        TransferOperation operation = activeTransfer;
        if (operation != null) {
            new Thread(operation::cancel, "savelab-cancel").start();
        }
    }

    private void showTransferStatus(TransferOperation operation, String message) {
        runOnUiThread(() -> {
            if (!isDestroyed() && activeTransfer == operation && !operation.isCanceled()) {
                browseStatus.setText(message);
            }
        });
    }

    private void exportBackup(File backup, String name, String hash) {
        pendingExport = backup;
        pendingExportHash = hash;
        Intent picker = new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/zip")
                .putExtra(Intent.EXTRA_TITLE, name);
        try {
            startActivityForResult(picker, EXPORT_BACKUP);
        } catch (ActivityNotFoundException error) {
            libraryStatus.setText("No Android file picker is available.");
        }
    }

    @Override
    protected void onActivityResult(int request, int result, Intent response) {
        super.onActivityResult(request, result, response);
        if (result != RESULT_OK || response == null || response.getData() == null) {
            if (request >= IMPORT_ZIP && request < IMPORT_ZIP + imported.length) {
                pendingImportDraft = 0;
            } else if (request == EXPORT_BACKUP) {
                pendingExport = null;
                pendingExportHash = null;
            }
            return;
        }
        Uri destination = response.getData();
        if (request >= IMPORT_ZIP && request < IMPORT_ZIP + imported.length) {
            long draft = pendingImportDraft;
            pendingImportDraft = 0;
            if (draft != 0) {
                importZip(destination, request - IMPORT_ZIP, draft);
            }
            return;
        }
        File source = pendingExport;
        if (request != EXPORT_BACKUP || source == null) {
            return;
        }
        pendingExport = null;
        String expectedHash = pendingExportHash;
        pendingExportHash = null;
        executor.execute(() -> {
            String message;
            try {
                if (expectedHash == null || !expectedHash.equals(SaveLibrary.hash(source))) {
                    throw new IOException("The ZIP no longer matches its saved checksum. Export stopped.");
                }
                try (OutputStream output = getContentResolver().openOutputStream(destination, "wt")) {
                    if (output == null) {
                        throw new IOException("Could not open the export destination.");
                    }
                    Files.copy(source.toPath(), output);
                }
                message = "ZIP copy exported.";
            } catch (IOException | SecurityException error) {
                message = error.getMessage() != null && error.getMessage().startsWith("The ZIP no longer")
                        ? error.getMessage() : "Could not export the ZIP. The source is still in SaveLab.";
            }
            String status = message;
            runOnUiThread(() -> {
                if (!isDestroyed()) {
                    libraryStatus.setText(status);
                    libraryStatus.setVisibility(View.VISIBLE);
                    if (tab == 3) {
                        setReviewStatus(status, status.equals("ZIP copy exported.") ? GREEN : AMBER);
                    } else if (tab == 2) {
                        importStatus.setText(status);
                    }
                }
            });
        });
    }

    private static String formatResults(List<Ps5Discovery.Console> consoles) {
        if (consoles.isEmpty()) {
            return "No PS5 replied. Leave it on the home screen and try its IPv4 address from Network settings.";
        }
        List<String> lines = new ArrayList<>();
        for (Ps5Discovery.Console console : consoles) {
            lines.add(console.name + " · " + console.displayFirmware() + "\n"
                    + console.address.getHostAddress() + " · "
                    + (console.standby ? "Standby" : "Responding"));
        }
        return String.join("\n\n", lines);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    @Override public void onBackPressed() {
        if (tab == 3) {
            showTab(2);
        } else if (tab == 2 || tab == 4 || tab == 0) {
            showTab(1);
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        state.putString("host", host.getText().toString());
        state.putInt("tab", tab);
        state.putLong("pendingImportDraft", pendingImportDraft);
        if (pendingExport != null) {
            state.putString("pendingExport", pendingExport.getPath());
            state.putString("pendingExportHash", pendingExportHash);
        }
        super.onSaveInstanceState(state);
    }

    @Override
    protected void onDestroy() {
        cancelActiveTransfer();
        TransferOperation decode = activeDecode;
        if (decode != null) {
            new Thread(decode::cancel, "savelab-decode-cancel").start();
        }
        executor.shutdownNow();
        authorizationExecutor.shutdownNow();
        super.onDestroy();
    }
}
