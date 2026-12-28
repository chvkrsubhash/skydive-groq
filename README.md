# Skydive Groq

Voice-and-screen control Android agent powered strictly by the **Groq API** via a FastAPI backend, with GitHub Actions CI building the installable debug APK automatically.

`GROQ_API_KEY` stays strictly in `backend/.env` — it is never bundled into the Android app.

## 1. Run the Backend

```bash
cd backend
cp .env.example .env
# Edit .env and set GROQ_API_KEY=gsk_...
pip install -r requirements.txt
uvicorn main:app --host 0.0.0.0 --port 8000
```

Quick check from your PC:
- `GET http://localhost:8000/health` → `{"status":"ok"}`

## 2. Build the Debug APK via GitHub Actions

Push the contents of `skydive-groq/` to the root of a GitHub repository on `main` (so `.github/workflows/build-apk.yml` is at the repo root).

1. Open the repository on GitHub → **Actions** tab.
2. Select **Build Android Debug APK** (runs automatically on push to `main`, or trigger manually via **Run workflow**).
3. Download the artifact **`skydive-groq-debug-apk`** (`app-debug.apk`).
4. Install `app-debug.apk` on your Android phone (Android 8.0 / API 26+).

## 3. Test on a Real Phone

1. Ensure your phone and PC are on the **same Wi-Fi network**.
2. Find your PC's local IP (`ipconfig` on Windows, `ifconfig`/`ip a` on macOS/Linux).
3. Open **Skydive Groq** on your phone:
   - Enter `http://<your-pc-ip>:8000` in **Backend URL**.
   - Tap **Save URL**, then tap **Test Backend (/health)** to confirm connectivity.
4. Enable all 3 permissions until every badge shows **ON**:
   - **Grant Mic**
   - **Open Overlay Settings** → allow display over other apps
   - **Open Accessibility Settings** → enable **Skydive Groq Screen Agent**
5. Tap **Start Floating Pill** (it stays visible when you switch to other apps).
6. **Voice test:** Press and **hold** the green **Voice** button, speak a goal (e.g., *"Open Settings"* or *"Scroll down"*), and release.
7. **Stop immediately:** Tap the red **Stop** button on the pill at any time to abort immediately.

## Safety Guards

- Hard-blocked Indian UPI & banking apps (`BLOCKED_PACKAGES` in `SkydiveAccessibilityService.kt`): Google Pay, PhonePe, Paytm, SBI YONO, ICICI iMobile, Axis Mobile.
- Backend system prompt instructs the model to stop immediately on UPI PIN, OTP, banking login, password fields, or final payment buttons.

