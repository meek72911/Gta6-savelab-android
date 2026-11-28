# GTA VI SaveLab for Android

SaveLab is a native Android utility for backing up PS5 saves and reviewing and exporting GTA VI story-save edits for title `PPSA01547`.

## What it does

- Discovers a PS5 on the same network and backs up saves after account approval.
- Keeps original encrypted ZIPs in a searchable local library and checks their SHA-256 before export.
- Opens the hosted GarlicSaves GTA VI editor from a selected backup and keeps each edit attempt separate.
- Reviews edited and freshly decrypted ZIPs for slot, account, container, and JSAV directory integrity before exporting a checked copy.

Console discovery, save browsing, and download were tested on retail PS5 firmware 14.23 in an earlier build. Android restore remains unverified, and the app ends at ZIP export. Local backups stay on the phone. GarlicSaves receives files when you submit them through its site or explicitly request a fresh decode.

## Build on Windows

Install Android SDK Platform 35, Build Tools 36.0.0, and a JDK such as the one bundled with Android Studio. Then run:

```powershell
./build-android.ps1
```

Use `-SdkRoot` and `-JavaRoot` if the default paths do not match your setup. The script produces and verifies `build/SaveLab-Android-0.5.0-debug.apk`. Android 9 or later is required. For an existing install signed with the same key, use `adb install -r` to keep its data. A new checkout generates its own debug key.

## Use SaveLab

1. On **Console**, discover your PS5 and authorize your phone with GarlicSaves.
2. Enter the save owner's decimal PSN account ID, browse your saves, and download a backup. Follow any console approval prompt.
3. On **Saves**, open a GTA VI backup and choose **Edit a copy**. Follow the GarlicSaves workflow, then import the edited and encrypted outputs.
4. Use **Review changes** to check the files and export the encrypted ZIP.

## Credits and license

SaveLab is licensed under [GPL-3.0](LICENSE). The console transfer research comes from [GarlicTransfer](https://github.com/earthonion/GarlicTransfer) by earthonion and contributors. [GarlicSaves](https://garlicsaves.com/about) provides the worker service and hosted editor. SaveLab is an independent project.
