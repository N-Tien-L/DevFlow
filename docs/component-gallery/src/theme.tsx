import {
  createContext,
  useContext,
  useEffect,
  useMemo,
  useState,
  type ReactNode,
} from "react";

type Theme = "light" | "dark";

type ThemeContextValue = {
  theme: Theme;
  setTheme: (theme: Theme) => void;
  toggle: () => void;
};

const STORAGE_KEY = "devflow-gallery-theme";

const ThemeContext = createContext<ThemeContextValue | null>(null);

function readTheme(): Theme {
  return typeof window !== "undefined" && window.localStorage.getItem(STORAGE_KEY) === "dark"
    ? "dark"
    : "light";
}

export function applyTheme(theme: Theme = readTheme()) {
  const root = document.documentElement;
  root.classList.toggle("dark", theme === "dark");
  root.style.colorScheme = theme;
}

export function GalleryThemeProvider({ children }: { children: ReactNode }) {
  const [theme, setTheme] = useState<Theme>(readTheme);

  useEffect(() => {
    applyTheme(theme);
    window.localStorage.setItem(STORAGE_KEY, theme);
  }, [theme]);

  const value = useMemo<ThemeContextValue>(
    () => ({
      theme,
      setTheme,
      toggle: () => setTheme((current) => (current === "dark" ? "light" : "dark")),
    }),
    [theme],
  );

  return (
    <ThemeContext.Provider value={value}>{children}</ThemeContext.Provider>
  );
}

export function useGalleryTheme() {
  const context = useContext(ThemeContext);
  if (!context) {
    throw new Error("useGalleryTheme must be used within GalleryThemeProvider");
  }
  return context;
}
