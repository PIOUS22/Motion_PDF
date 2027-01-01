# Motion Pdf (Kotlin, Jetpack Compose)

Every push to `main` builds a signed APK and publishes it as a new GitHub release (1.0.N).
The app checks the latest release, notifies you, and installs the update over the old version.

## New design (tabs: Home, Files, Tools, Favorites, Settings)

- Opens PDF, Word, Excel, PowerPoint and picture files. Office files are read-only and show content, not exact layout.
- Tools: scan (Google document scanner, needs Google Play services), OCR in English and Bangla (Tesseract; the language file is downloaded on first use), merge, split, compress, protect, convert, signature, manage pages.
- Notes, Study, Flashcards, Bookmarks, Highlights and Account are under Settings, "Study and more".
- Image editing works on pictures and signatures added in the app, not on pictures already printed in a PDF.
- Bangla menus cover the main screens only.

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

## Accounts, cloud sync and admin (Supabase)

Without these steps the app builds and works, but with no sign-in screens.

1. Create a free project at supabase.com. Save the database password.
2. **SQL Editor**: paste all of `supabase/setup.sql` and press Run.
3. **Authentication > URL Configuration**: add `motionpdf://auth` to Redirect URLs.
4. Email: Supabase's built-in sender only mails your own team and cannot show a code. Under
   **Authentication > SMTP Settings** add your own SMTP (for example Brevo's free plan).
5. **Authentication > Emails > Confirm signup**: put `{{ .Token }}` in the message, for example
   `Your Motion Pdf code is {{ .Token }}`. Set the email code length to 6 under
   **Authentication > Providers > Email**.
6. GitHub repository secrets: `SUPABASE_URL` (Project URL) and `SUPABASE_ANON_KEY` (the anon or
   publishable key). Never use the service_role or secret key.
7. Create your account in the app, then run in SQL Editor:
   `update public.profiles set is_admin = true where email = 'you@example.com';`
   Sign out and in again to see **Profile > Admin**.
8. Optional, for Continue with Google: create an OAuth client in Google Cloud and enter it under
   **Authentication > Providers > Google**.

Free projects pause after about a week without use; restore them from the Supabase dashboard.

## Study assistant

Needs your own Anthropic API key (Settings > AI settings). API use is billed to you.
The key stays on the phone and is left out of backups.

## Update alerts

The app checks each time it opens and about every 15 minutes in the background. A new release shows a
pop-up notification and an Update dialog. Android may delay background checks to save battery.

## PDF editing

- **Edit text tool**: tap a line, or drag a box, and change the words, colour, size or bold. The old
  letters are removed from the page and the new ones written on the same line. The PDF's own font is
  used when it has all the letters needed; otherwise a similar font. Bangla is added as a picture.
- On scanned pages, and where text sits inside a reusable block, the area is covered instead.
- **Save** makes the edits part of the PDF kept in the app. This cannot be undone.
- **Save as copy** adds a second document to the library with the same edits, still editable.
- **Export to phone** writes a PDF file that other apps can open.
- **Edit pages** rotates, reorders, deletes, extracts and merges pages, saved as a new document.
- The file you imported from is never changed. Password-protected PDFs cannot be saved with edits.

## Document tools

Open a PDF, then **menu > Document tools**: watermark (text or picture), page numbers, header and footer,
background, border, crop, split, export text or page pictures, smaller file, password, and properties.
Results are saved as new documents. Blank and duplicate pages are under **Edit pages**.

- Crop hides the edges but does not erase them.
- A protected copy is saved to your phone, not kept in the library.

## Not included

- Payments (the Upgrade button says Coming soon)
- Bangla app menus
- Reading text from scanned pages (OCR)
- Re-flowing whole paragraphs or pages after an edit

## Credits

Inter font by The Inter Project Authors, SIL Open Font License 1.1.

## Editing bar, stamp and measure

- **Edit text** opens a bottom bar: keyboard, add text, font, size, bold, italic, underline, strikethrough and colour. Tap a line or drag a box, change it, then **Apply**.
- **Stamp** places APPROVED, DRAFT and similar marks. **Measure** shows the length between two points on the page.
- **Move** selects shapes, arrows, stamps, signatures, pictures, drawings, text boxes and tables: drag, resize, duplicate, delete.
- **Text box** and **Table**: drag on the page to draw one. Edit it later with Move.
- **Word**: plus button, New Word document; or open a .docx and tap the pencil. Paragraphs, headings, B/I/U, size,
  alignment and tables. Pictures, headers and page setup in existing files are kept. Formatting is per paragraph.
- **Add folder** (plus button or Files): copies every PDF, Word, Excel, PowerPoint and picture file of a phone folder,
  keeping the folder's name and subfolders. Up to 500 files per folder.
  The app folder then follows the phone folder each time you return to the app: new, changed, renamed and deleted
  files. One way only (phone to app). A copy you edited or marked is never overwritten or deleted.
  Press and hold the folder to stop syncing.
- **New files**: pick PDF, Word, Excel or PPT on Home to get its New button and quick actions. Excel cells and
  PowerPoint text boxes can be edited; formulas are calculated by Excel, not by the app.
- **Word editor**: pages on screen, Text, Paragraph and Insert panels, undo and redo, comments, bullets, numbering,
  colours and highlight. It saves by itself. Page breaks on screen are estimates.
- **Phone storage** (Files tab): file manager for the phone and memory card. Needs "All files access".
  Copy, cut, paste, rename, delete (Trash with restore, or forever), new folder or text file, search, sort, hidden
  files, favorites, details, share, open with, ZIP and extract, list or grid view, and a menu on every item with
  Move to and Copy to. PDF and Office files open as a copy in the library.
- **Shape** offers 8 shapes, outlined or filled. **Arrow** offers 7 styles. Tap the tool to choose.
- **Stamp** also saves your own stamps (words, color, border), with an optional date and size. Drag a stamp to move it.
- In **Edit text**, lines have dashed boxes: tap to edit, scroll with one finger, press and hold then drag for an area.
- Full screen keeps all tools (**Hide tools** gives a clean page). Sideways, the bars are joined so the page stays large.
- Added text and stamps can be dragged while **Edit text** is selected.
