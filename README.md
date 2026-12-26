# Motion Pdf (Kotlin, Jetpack Compose)

Every push to `main` builds a signed APK and publishes it as a new GitHub release (1.0.N).
The app checks the latest release, notifies you, and installs the update over the old version.

## One-time setup

1. The repository must be **public** (the app reads releases without a login).
2. Repository **Settings > Secrets and variables > Actions > New repository secret**, add both
   values from the private `signing-secrets.txt` file:
   - `KEYSTORE_BASE64`
   - `KEYSTORE_PASSWORD`
3. Upload the project files to the repository. From a phone, upload `MotionPdf-kotlin.zip`
   to the repository, open **Code > Codespaces > Create codespace**, and run:

       git ls-files -z | grep -zv 'MotionPdf-kotlin.zip' | xargs -0 -r git rm -q
       unzip -o MotionPdf-kotlin.zip && rm MotionPdf-kotlin.zip
       git add -A && git commit -m "Motion Pdf in Kotlin" && git push

   The first command removes the old project files (they stay in git history).
4. Open the **Actions** tab. When the run is green, download the APK from **Releases** and install it.

## Rules that keep updates working

- Never upload `signing-secrets.txt` or the key to the repository.
- Keep a private copy of that file. A new key means users must uninstall first.
- Do not change `applicationId`.
- Do not rename `release.yml`: its run number is the version number, and a rename restarts it at 1.
- When database tables change, add the migration in `Db.onUpgrade`.

## Study assistant

Needs your own Anthropic API key (Settings > AI settings). API use is billed to you.
The key stays on the phone and is left out of backups.

## PDF editing

- **Save with marks** writes highlights, drawings, text and comments into a new PDF.
- **Edit pages** rotates, reorders, deletes, extracts and merges pages, saved as a new document.
- The original PDF is never changed. Password-protected PDFs cannot be edited.

## Not included

- Sync between devices (needs a server; use Backup and restore)
- Reading text from scanned pages (OCR)
- Changing the words already printed in a PDF

## Credits

Inter font by The Inter Project Authors, SIL Open Font License 1.1.
