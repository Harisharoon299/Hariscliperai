# Build the APK from your phone (free)

You need: a free GitHub account and the free **Termux** app (install from F-Droid, not the Play Store).

## 1. Create an empty repository
In your phone browser: github.com → New repository → name it `HarisClipAI` → Create (leave it empty).

## 2. Create an access token
GitHub → Settings → Developer settings → Personal access tokens → Tokens (classic) → Generate.
Tick **repo** and **workflow**. Copy the token.

## 3. Push the project from Termux
Download `HarisClipAI-phase1.zip` to your phone's Downloads folder, then in Termux:

```
pkg update -y && pkg install -y git unzip
termux-setup-storage
cd ~
unzip ~/storage/downloads/HarisClipAI-phase1.zip
cd HarisClipAI
git config --global user.name "Your Name"
git config --global user.email "you@example.com"
git init -b main
git add .
git commit -m "Phase 1"
git remote add origin https://github.com/YOUR_USERNAME/HarisClipAI.git
git push -u origin main
```
When asked for a password, paste the token.

## 4. Get the APK
GitHub → your repo → **Actions** → "Build debug APK" (takes about 5–10 minutes the first time).
- Green check: open the repo's **Releases** → "Debug build" → tap `app-debug.apk` → install
  (Android will ask you to allow installs from your browser).
- Red X: open the run, copy the red error lines and send them to Claude to fix.
