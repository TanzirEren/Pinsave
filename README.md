# Pinsave (com.pinsave.in)

Pinterest video downloader — Kotlin + Jetpack Compose.

## Build on GitHub Actions
1. Create a new GitHub repo and upload everything in this folder (keep the `.github` folder).
2. Open **Actions → Build Pinsave APK → Run workflow** (it also runs on every push).
3. Download the APK from the run's **Artifacts → Pinsave-apk**.

`signing/pinsave.jks` is a ready keystore (password `pinsave123`, alias `pinsave`) so every build is signed
with the same key and updates install over each other. Delete it from the repo if the repo is public and generate your own.

Code package is `com.pinsave.app` (`in` is a reserved word in Kotlin/Java); the installed app id is `com.pinsave.in`.
