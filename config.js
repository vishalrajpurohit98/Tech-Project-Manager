// Firebase settings for cloud sync (Google sign-in + Firestore).
// Leave as null to run without sign-in: progress is then saved only in this browser.
// Get these values from Firebase console → Project settings → Your apps → Web app → SDK setup and configuration.
// These keys are not secret: access to data is protected by Firestore security rules (firestore.rules).
window.FIREBASE_CONFIG = null;

/* Example — replace with your own project's values and remove the line above:
window.FIREBASE_CONFIG = {
  apiKey: "AIza...",
  authDomain: "your-project-id.firebaseapp.com",
  projectId: "your-project-id",
  storageBucket: "your-project-id.firebasestorage.app",
  messagingSenderId: "123456789012",
  appId: "1:123456789012:web:abc123def456"
};
*/
