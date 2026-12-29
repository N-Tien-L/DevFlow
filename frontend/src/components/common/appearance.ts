const key = 'devflow.appearance';

export function setAppearance(dark: boolean, remember = true) {
  document.documentElement.classList.toggle('dark', dark);
  if (remember) {
    try {
      localStorage.setItem(key, dark ? 'dark' : 'light');
    } catch {
      // Private browsing may allow in-memory theme changes only.
    }
  }
}

export function initializeAppearance() {
  let saved: string | null = null;
  try {
    saved = localStorage.getItem(key);
  } catch {
    // Use the browser preference when storage is unavailable.
  }
  setAppearance(saved === 'dark' || (!saved && !!window.matchMedia?.('(prefers-color-scheme: dark)').matches), false);
}
