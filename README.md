# Motion Pdf

## Setup (once)
1. Create a **public** GitHub repository (the app cannot read releases of a private one).
2. Settings > Secrets and variables > Actions: add `KEYSTORE_BASE64` and `KEY_PASSWORD` from SECRETS.txt.
3. Upload everything in this folder, including `.github`, to the `main` branch.

## Updates
Each push to `main` builds, signs and publishes release `vN`. The app checks when opened and about every 6 hours.

Keep SECRETS.txt private and backed up. A different key means users must uninstall first.
