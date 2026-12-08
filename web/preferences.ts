type ThemeMode = "system" | "dark" | "light";
type GridDensity = "compact" | "default" | "comfortable";

interface Preferences {
  theme: ThemeMode;
  density: GridDensity;
  dataSaver: boolean;
  autoCheckUpdates: boolean;
}

const STORAGE_KEY = "pinit:preferences";

const DEFAULTS: Preferences = {
  theme: "system",
  density: "default",
  dataSaver: false,
  autoCheckUpdates: true,
};

const DENSITY_COLUMN_WIDTH: Record<GridDensity, number> = {
  compact: 196,
  default: 236,
  comfortable: 284,
};

const DARK_THEME_COLOR = "#141414";
const LIGHT_THEME_COLOR = "#eeeeee";

const listeners = new Set<() => void>();
const systemLight = matchMedia("(prefers-color-scheme: light)");

function loadPreferences(): Preferences {
  try {
    const raw = localStorage.getItem(STORAGE_KEY);
    if (!raw) return { ...DEFAULTS };
    const parsed = JSON.parse(raw) as Partial<Preferences>;
    return {
      theme: parsed.theme === "dark" || parsed.theme === "light" || parsed.theme === "system" ? parsed.theme : DEFAULTS.theme,
      density:
        parsed.density === "compact" || parsed.density === "default" || parsed.density === "comfortable"
          ? parsed.density
          : DEFAULTS.density,
      dataSaver: typeof parsed.dataSaver === "boolean" ? parsed.dataSaver : DEFAULTS.dataSaver,
      autoCheckUpdates: typeof parsed.autoCheckUpdates === "boolean" ? parsed.autoCheckUpdates : DEFAULTS.autoCheckUpdates,
    };
  } catch {
    return { ...DEFAULTS };
  }
}

let current: Preferences = loadPreferences();

function resolvedTheme(mode: ThemeMode = current.theme): "dark" | "light" {
  if (mode === "system") return systemLight.matches ? "light" : "dark";
  return mode;
}

function applyPreferences() {
  const effective = resolvedTheme();
  document.documentElement.dataset.theme = effective;
  document.documentElement.dataset.density = current.density;
  const meta = document.querySelector<HTMLMetaElement>('meta[name="theme-color"]');
  if (meta) meta.content = effective === "light" ? LIGHT_THEME_COLOR : DARK_THEME_COLOR;
}

function savePreferences() {
  try {
    localStorage.setItem(STORAGE_KEY, JSON.stringify(current));
  } catch {
    return;
  }
}

function preferences(): Preferences {
  return current;
}

function updatePreferences(patch: Partial<Preferences>) {
  current = { ...current, ...patch };
  savePreferences();
  applyPreferences();
  listeners.forEach((fn) => fn());
}

function resetPreferences() {
  current = { ...DEFAULTS };
  savePreferences();
  applyPreferences();
  listeners.forEach((fn) => fn());
}

function toggleTheme() {
  const next: ThemeMode = resolvedTheme() === "dark" ? "light" : "dark";
  updatePreferences({ theme: next });
  return next;
}

function columnWidthForDensity() {
  return DENSITY_COLUMN_WIDTH[current.density];
}

function onPreferencesChange(fn: () => void) {
  listeners.add(fn);
  return () => {
    listeners.delete(fn);
  };
}

function initPreferences() {
  applyPreferences();
  systemLight.addEventListener("change", () => {
    if (current.theme === "system") {
      applyPreferences();
      listeners.forEach((fn) => fn());
    }
  });
}

export {
  columnWidthForDensity,
  initPreferences,
  onPreferencesChange,
  preferences,
  resetPreferences,
  resolvedTheme,
  toggleTheme,
  updatePreferences,
};
export type { GridDensity, Preferences, ThemeMode };
