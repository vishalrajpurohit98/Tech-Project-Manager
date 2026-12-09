# Study Hub

Notes, practice tests (960 scenario questions across 6 subjects, 8 chapters each), a 90-day study plan with timetable and calendar,
an AI tutor (Google Gemini), and Word/PDF/Excel export — in a single web page.

With Firebase configured, you sign in with Google and your progress (test scores, notes, highlights,
"My notes", study-plan ticks and moved dates) syncs to Cloud Firestore across devices.
Without Firebase, everything still works and is saved in the browser only.

---

## Repository layout

| Path | What it is |
|---|---|
| `index.html` | The built app. This is what gets deployed. |
| `config.js` | Your Firebase web config (`window.FIREBASE_CONFIG`). `null` = local-only mode. |
| `src/template.html` | App source (HTML, CSS, JavaScript). |
| `data/notes.json` | Notes for all 48 chapters (6 subjects × 8 chapters). |
| `data/questions.json` | Built-in practice sets (one 20-question scenario set per chapter). |
| `data/plan.json` | 90-day plan (from `90-Day-Study-Plan.xlsx`). |
| `tools/build.py` | Rebuilds `index.html` from `src/` and `data/`. |
| `firestore.rules` | Security rules: each user can only access their own data. |
| `firebase.json`, `.firebaserc` | Firebase Hosting + Firestore settings. |
| `.github/workflows/` | Auto-deploy to Firebase Hosting (on push) or GitHub Pages (manual). |

`index.html` is already built. After editing `src/` or `data/`, run `python tools/build.py`
(the GitHub Action also does this on every deploy).

---

## 1. Create the Firebase project

1. Go to <https://console.firebase.google.com> → **Create a project** (Google Analytics is optional).
2. **Build → Firestore Database → Create database**. Choose a location (for India, `asia-south1` Mumbai),
   start in **production mode**.
3. **Build → Authentication → Get started → Sign-in method → Google → Enable** (set a support email) → Save.
4. **Project settings (gear) → General → Your apps → Web (`</>`)**. Register an app
   (no need to tick Firebase Hosting here). Copy the `firebaseConfig` object.

## 2. Add your config

Open `config.js` and replace `window.FIREBASE_CONFIG = null;` with your values:

```js
window.FIREBASE_CONFIG = {
  apiKey: "AIza...",
  authDomain: "your-project-id.firebaseapp.com",
  projectId: "your-project-id",
  storageBucket: "your-project-id.firebasestorage.app",
  messagingSenderId: "123456789012",
  appId: "1:123456789012:web:abc123def456"
};
```

These values are safe to commit — they identify the project; they don't grant access.
Access is controlled by `firestore.rules`. (If you prefer not to commit them, keep `null` in the repo and use the
`FIREBASE_WEB_CONFIG` secret described in step 6.)

Also put your project id in `.firebaserc` (replace `your-project-id`).

## 3. Firestore data model and rules

All data lives under the signed-in user:

```
users/{uid}/sets/{setKey}         custom/generated question sets (built-in sets are not stored)
users/{uid}/attempts/{a<time>}    every test attempt (score, answers, date)
users/{uid}/notes/{topicId}       edited notes HTML, highlights, notes on text, "My notes"
users/{uid}/plan/state            study-plan settings: enabled, start date, moved items, ticks
```

`firestore.rules` allows a user to read/write only `users/{their uid}/**`; everything else is denied.
No indexes are needed.

## 4. Test locally

Google sign-in needs `http://` (it does not work from `file://`):

```bash
python -m http.server 8080
# open http://localhost:8080
```

`localhost` is an authorised domain by default. Click **Sign in** in the top bar.

## 5. Deploy manually (Firebase CLI)

```bash
npm install -g firebase-tools
firebase login
firebase use your-project-id
firebase deploy --only hosting,firestore:rules
```

Your site: `https://your-project-id.web.app`.

## 6. Deploy automatically from GitHub (recommended)

1. Push this folder to a new GitHub repository (branch `main`).
2. Create a service account key:
   Google Cloud console → IAM & Admin → Service accounts (same project) → **Create service account** →
   roles **Firebase Hosting Admin**, **Firebase Rules Admin** and **Service Account User** → Keys → Add key → JSON.
   (Alternative: run `firebase init hosting:github` locally — it creates the account and secret for you.)
3. In GitHub: **Settings → Secrets and variables → Actions → New repository secret**:
   - `FIREBASE_SERVICE_ACCOUNT` — the whole JSON key file contents
   - `FIREBASE_PROJECT_ID` — e.g. `study-hub-12345`
   - `FIREBASE_WEB_CONFIG` *(optional)* — your config as JSON, e.g.
     `{"apiKey":"...","authDomain":"...","projectId":"...","storageBucket":"...","messagingSenderId":"...","appId":"..."}`
4. Every push to `main` builds `index.html`, deploys Hosting and the Firestore rules
   (`.github/workflows/deploy-firebase.yml`).

### Optional: GitHub Pages instead

Settings → Pages → Source: **GitHub Actions**, then run **Deploy to GitHub Pages** from the Actions tab.
Add `<your-user>.github.io` in Firebase **Authentication → Settings → Authorized domains**, and deploy the rules once
with `firebase deploy --only firestore:rules`.

---

## AI tutor (Gemini)

Select text in the notes → **✦ Ask AI** (or the **✦ Ask AI** button on a topic). In **Settings**, choose Gemini,
paste a free API key from <https://aistudio.google.com/apikey>, and **Save key & load models**. The list shows the
free-tier Flash / Flash-Lite models, newest first. The key is stored only in that browser (never in Firestore).

## Study plan module

Top bar → **Modules** → turn on **Study plan & timetable**. This adds the **Timetable** tab (Today, Calendar,
All days), progress tracking, ticks, moving topics to other dates, changing the start date, and a plan card on each
topic. Turn it off to hide all of it; your data is kept.

## Notes on data

- Signing in merges this browser's data with your cloud data (newest notes/plan win; attempts are combined).
- Signing out keeps the local copy on that device.
- To reset a user's cloud data, delete `users/{uid}` in the Firestore console.

## Updating content

- Notes: edit `data/notes.json`. Questions: edit `data/questions.json`. Plan: edit `data/plan.json`
  (`start` date and `days` with `n` = new chapter ids, `r` = revision chapter ids, `t` = test text).
- Run `python tools/build.py`, commit, push.

## Android app (APK)

The workflow `.github/workflows/build-apk.yml` wraps the built app in an Android app (Capacitor) and
publishes `StudyHub.apk` on the repository's **Releases** page under the tag `apk-latest`.

- It runs on every push to `main` that changes the app, and can be started by hand from
  **Actions → Build Android APK → Run workflow**.
- On the phone: open the Releases page, download `StudyHub.apk`, open it and allow installing from the browser.
- The app carries its own copy of the notes and tests, so it works offline. Diagrams, AI features and
  Excel/Word export still need the internet. Progress is stored inside the app on that phone.

**Keep updates installable (recommended, once).** Without a signing key each build is signed with a
one-off key, and Android refuses to install a newer build over an older one until the old app is
uninstalled (which clears its saved progress). To avoid that, create a key once and store it as secrets:

```bash
keytool -genkeypair -v -keystore studyhub.jks -alias studyhub -keyalg RSA -keysize 2048 -validity 10000
base64 -w0 studyhub.jks      # copy the output
```

In the repository: **Settings → Secrets and variables → Actions → New repository secret**

- `ANDROID_KEYSTORE_BASE64`: the base64 text
- `ANDROID_KEYSTORE_PASSWORD`: the password you typed (use the same one for the key)

Keep `studyhub.jks` safe and never commit it.

The wrapper settings (app name, app id) are in `android-app/capacitor.config.json`.
