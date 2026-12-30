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
| `index.html` | The app. This is what gets deployed. |
| `config.js` | Your Firebase web config (`window.FIREBASE_CONFIG`). `null` = local-only mode. |
| `src/template.html` | Older app source, kept for reference. |
| `data/notes.json` | Notes for all 48 chapters (6 subjects × 8 chapters). |
| `data/questions.json` | Built-in practice sets (one 20-question scenario set per chapter). |
| `data/plan.json` | 90-day plan (from `90-Day-Study-Plan.xlsx`). |
| `tools/build.py` | Old build script. Do not run it: it would replace `index.html` with an older app. |
| `firestore.rules` | Security rules: each user can only access their own data. |
| `firebase.json`, `.firebaserc` | Firebase Hosting + Firestore settings. |
| `.github/workflows/` | Auto-deploy to Firebase Hosting (on push) or GitHub Pages (manual). |

`index.html` is the app: edit it directly. **Do not run `tools/build.py`**: `src/template.html` is an older version
without interview prep, the note editor and the current design, so building would overwrite the app with it.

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

`localhost` is an authorised domain by default. Open **Account** and choose **Sign in to sync**.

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

**Account → Plan and reminders → Study plan** turns on the **Timetable** tab (Today, Calendar, All days), ticks,
moving topics to other dates, changing the start date, and the plan dates at the end of each chapter. Turn it off to
hide all of it; your data is kept.

## Finding things

Phones have tabs at the bottom, wider screens a menu on the left: **Home**, **Learn** (subjects and search),
**Interview**, **Timetable** and **Progress**. The round person button (or *Account* in the left menu) holds sign-in,
plan and reminders, dark mode, starred items, the AI tutor, Word import and downloads.

## Study features

- **Revision check**: a revision in the timetable opens the chapter's *Remember this* points, then a
  5-question check. It counts as done only at 70% or more; otherwise retake it.
- **Missed questions** come back first in later checks and in *Progress → Practise missed* until you
  answer each one right twice.
- **Mixed tests**: the weekly test days and *Progress → Start mixed test* draw 20 questions from all the
  chapters you have covered, across subjects.
- **Progress** tab: chapters learned, average score, revisions on time, score by subject over 8 weeks,
  and your weakest chapters.
- **Focus mode** (*⋯* menu on a chapter, or press F; Esc to leave) hides everything but the notes. The app
  remembers where you stopped reading and offers *Continue reading*.
- **Why not the others**: after each answer, every wrong option shows one line on why it is wrong, with
  your own pick marked. All 960 questions have these lines (the `whyWrong` field in `data/questions.json`).
- **Quick cards**: Home or Progress → *Quick cards*. About 12 cards from the *Remember this* boxes of the
  chapters you have learned, for a 5-minute session; the ones you miss come back first. Swipe or use the
  arrow keys.
- **Missed days**: unfinished study moves to the next study day by itself and the plan gets longer (*Undo* puts
  the dates back). Weekly and monthly tests keep their dates; the final test stays last. *Can't study today* on the
  Timetable tab moves today's study on.
- **Note editor**: *⋯* → *Edit notes*, then tap a card. Formatting bar (headings, bold, lists, highlight colours, tables,
  pictures, flows), and a menu on each card to add, move, duplicate, change type, delete or restore the original.
  Undo and redo work throughout, and deleted cards can be brought back.
- **Reading**: *Sections* jumps within a chapter, swiping left or right changes chapter, tapping a diagram opens it
  full screen with zoom, and each chapter ends with *Mark as done* and *Test yourself*.
- **Text size**: *⋯* → *Text size* on a chapter sets the notes text size (85–160%).
- **Search this chapter**: *⋯* → *Search this chapter* (or Ctrl+F). Every match is highlighted; use ‹ › (or
  Enter / Shift+Enter) to move between them. Search across all chapters is on the *Learn* tab.
- Home and Timetable show the **time left today** (for example *1h 20m*), and the Android app gives a
  light buzz on right and wrong answers.

## Notes on data

- Signing in merges this browser's data with your cloud data (newest notes/plan win; attempts are combined).
- Signing out keeps the local copy on that device.
- To reset a user's cloud data, delete `users/{uid}` in the Firestore console.

## Updating content

- Colours and look: the last `<style>` block in `index.html`, `modern-ui`. The colours for light and dark mode are at its top.
- Notes: edit `data/notes.json`. Questions: edit `data/questions.json`. Plan: edit `data/plan.json`
  (`start` date and `days` with `n` = new chapter ids, `r` = revision chapter ids, `t` = test text).
- `data/ch/` holds the notes the app loads. Do not run `tools/build.py` (see *Repository layout*). Commit and push.

## Android app (APK)

The workflow `.github/workflows/build-apk.yml` wraps the built app in an Android app (Capacitor) and
publishes `StudyHub.apk` on the repository's **Releases** page under the tag `apk-latest`.

- It runs on every push to `main` that changes the app, and can be started by hand from
  **Actions → Build Android APK → Run workflow**.
- On the phone: open the Releases page, download `StudyHub.apk`, open it and allow installing from the browser.
- The app carries its own copy of the notes, tests, diagram engine and export libraries, so notes,
  diagrams, tests and Word/PDF/Excel downloads all work offline. Only the AI features need the internet.

**What works differently in the app**

- **Sign-in and sync (one setting needed).** Google's sign-in window is blocked inside Android apps, so
  the app signs in with email and password instead. Do this once:
  1. Firebase console → **Authentication → Sign-in method → Email/Password** → turn on → Save.
  2. On the website (computer), sign in with Google, open **Account → Manage → Set app password**.
  3. In the app tap **Sign in** and use the same email with that password. Notes, scores, missed
     questions and the timetable then sync between the website and the phone.
     You can also tap **New account** in the app to start with email only.
- **Downloads** (Word, PDF, Excel, offline copy) are saved to **Documents/StudyHub** on the phone, and
  you can open or send them from the share sheet.
- **Daily reminder**: Account → Plan and reminders → Daily reminder. The app asks for notification permission and schedules
  the next 14 days ("Day 12 · 1 new chapter + 2 revisions · about 40 min"). Opening the app refreshes
  them. Tapping one opens the timetable.
- **Listen** reads the chapter aloud with the phone's own text-to-speech voice by default, and **keeps going with the screen off**, with play/pause/skip on the
  lock screen and in the notification. Pick a **natural voice** (Gemini voices such as Kore, Charon or
  Sulafat) or the phone's voice in the player. The natural voice uses the Gemini API key you added in the
  AI tutor settings. Audio is saved on the phone, so replaying a chapter costs nothing. If the key's limit
  runs out, the phone's voice reads the rest.
  *Phone voices* in the same list are free with no limit: **Phone's chosen voice** uses whatever engine and
  voice you set in Android Settings → Text-to-speech output (for example a natural open-source engine such
  as Marmalade TTS, SherpaTTS or VoxSherpa), or pick one of the phone's English voices by name.
- **Home-screen widget**: long-press the home screen → Widgets → Study Hub. Shows today's plan (for example
  *Day 12 · 1 new chapter + 2 revisions · about 40 min left*) with a **Start** button that opens the next item.
- **Shortcuts**: long-press the app icon for *Today's plan*, *Quick cards* and *Continue reading*.
- **Share to Study Hub**: in any app (Chrome, WhatsApp, email, Files) tap Share → Study Hub to add text, a
  link or a PDF's text to a chapter's *My notes*.
- **Fingerprint lock** (Account → Plan and reminders): asks for your fingerprint, face or phone PIN when the
  app opens and after a minute away.
- **Update available**: the app checks the Releases page and offers new builds. Account → Plan and reminders → App updates →
  *Check now* checks straight away.
- **Offline**: progress, notes and scores are kept on the phone while offline and sync when you're back
  online. A small dot on the account button shows you're offline.
- The phone's back button closes dialogs, leaves focus mode, then goes back to Home.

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

Keep `studyhub.jks` safe and never commit it. The first signed build will not install over a debug build,
so uninstall the old app one last time; every later build then updates in place.

The wrapper settings (app name, app id) are in `android-app/capacitor.config.json`.
