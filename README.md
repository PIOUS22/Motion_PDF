# Motion Pdf
## Setup (once)
1. Create a **public** GitHub repository with branch `main`.
2. Settings > Secrets and variables > Actions: add `KEYSTORE_BASE64` and `KEYSTORE_PASSWORD` from SECRETS.txt.
3. Upload these files, including `.github/workflows/release.yml`.
4. Wait for the Actions run, then install `app.apk` from Releases.

Every push to main publishes a new release. Never change or lose the signing key.
