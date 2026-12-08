import {
  ArrowLeft,
  Bug,
  ChevronRight,
  Copy,
  Database,
  Download,
  Info,
  Keyboard,
  RefreshCw,
  RotateCcw,
  Search,
  SlidersHorizontal,
  Trash2,
  Upload,
  type IconNode,
} from "lucide";
import { button, confirmDialog, el, icon } from "./dom.ts";
import { copyDiagnostics, openReportProblemDialog } from "./diagnostics.ts";
import { reloadLibrary } from "./library.ts";
import { onPageLifecycle } from "./navigation.ts";
import {
  onPreferencesChange,
  preferences,
  resetPreferences,
  resolvedTheme,
  updatePreferences,
  type GridDensity,
  type ThemeMode,
} from "./preferences.ts";
import { plural, state } from "./state.ts";
import { toast, toastError } from "./toast.ts";
import {
  apkDownloadLink,
  applyUpdate,
  changeUpdateChannel,
  checkForUpdates,
  hasAvailableUpdate,
  latestApkInfo,
  onUpdateChange,
  updateState,
  versionText,
  type UpdateChannel,
} from "./updates.ts";

type SettingsSectionId = "general" | "library" | "updates";

interface NavItem {
  id: SettingsSectionId;
  label: string;
  iconNode: IconNode;
  cluster: number;
}

const NAV_ITEMS: NavItem[] = [
  { id: "general", label: "General", iconNode: SlidersHorizontal, cluster: 0 },
  { id: "library", label: "Library & Data", iconNode: Database, cluster: 0 },
  { id: "updates", label: "About & Updates", iconNode: Info, cluster: 1 },
];

const MOBILE_MEDIA = matchMedia("(max-width: 768px)");
const RECENT_KEY = "recentSearches";

let indexScrollY = 0;
let lastAppRoute = "feed";
let activeSearchInput: HTMLInputElement | null = null;

function rememberNonSettingsRoute(route: string) {
  if (route && !route.startsWith("settings")) lastAppRoute = route;
}

function exitSettings() {
  location.hash = `#/${lastAppRoute || "feed"}`;
}

function normalizeSection(arg: string): SettingsSectionId | null {
  const clean = arg.split("/")[0]?.toLowerCase() ?? "";
  if (clean === "general" || clean === "appearance") return "general";
  if (clean === "library" || clean === "data") return "library";
  if (clean === "updates" || clean === "about") return "updates";
  return null;
}

function segmentedControl<T extends string>(
  label: string,
  options: { value: T; label: string }[],
  current: T,
  onChange: (value: T) => void,
  disabled = false,
) {
  const buttons = options.map((option) => {
    const active = option.value === current;
    const node = el("button", {
      className: active ? "segment active" : "segment",
      type: "button",
      textContent: option.label,
      disabled,
    });
    node.setAttribute("aria-pressed", String(active));
    node.addEventListener("click", () => {
      if (option.value !== current) onChange(option.value);
    });
    return node;
  });
  return el("div", { className: "segments settings-segmented", role: "group", ariaLabel: label }, ...buttons);
}

function settingsRow(title: string, description: string, control: HTMLElement, keywords = "") {
  const row = el(
    "div",
    { className: "settings-row" },
    el(
      "div",
      { className: "settings-label" },
      el("span", { className: "settings-row-title", textContent: title }),
      description ? el("span", { className: "settings-row-desc", textContent: description }) : "",
    ),
    el("div", { className: "settings-control" }, control),
  );
  row.dataset.search = `${title} ${description} ${keywords}`.toLowerCase();
  return row;
}

function switchRow(title: string, description: string, checked: boolean, onChange: (checked: boolean) => void, keywords = "") {
  const input = el("input", {
    type: "checkbox",
    className: "settings-switch",
    checked,
  });
  input.setAttribute("role", "switch");
  input.setAttribute("aria-checked", String(checked));
  input.addEventListener("change", () => {
    input.setAttribute("aria-checked", String(input.checked));
    onChange(input.checked);
  });
  const row = el(
    "label",
    { className: "settings-row clickable" },
    el(
      "div",
      { className: "settings-label" },
      el("span", { className: "settings-row-title", textContent: title }),
      el("span", { className: "settings-row-desc", textContent: description }),
    ),
    el("div", { className: "settings-control" }, input),
  );
  row.dataset.search = `${title} ${description} ${keywords}`.toLowerCase();
  return row;
}

function shortcutRow(action: string, combos: string[][]) {
  const keys = el("div", { className: "shortcut-keys" });
  combos.forEach((combo, comboIndex) => {
    if (comboIndex > 0) keys.append(el("span", { className: "shortcut-or", textContent: "or" }));
    combo.forEach((key) => keys.append(el("kbd", { className: "kbd", textContent: key })));
  });
  const row = el(
    "div",
    { className: "settings-row compact" },
    el("div", { className: "settings-label" }, el("span", { className: "settings-row-title", textContent: action })),
    el("div", { className: "settings-control" }, keys),
  );
  row.dataset.search = `keyboard shortcut ${action} ${combos.flat().join(" ")}`.toLowerCase();
  return row;
}

function settingsGroup(title: string, rows: HTMLElement[]) {
  const group = el(
    "div",
    { className: "settings-group" },
    el("h2", { className: "settings-group-title", textContent: title }),
    el("div", { className: "settings-card" }, ...rows),
  );
  group.dataset.groupTitle = title.toLowerCase();
  return group;
}

function generalSection() {
  const prefs = preferences();
  const isMac = /mac/i.test(navigator.platform);
  const mod = isMac ? "⌘" : "Ctrl";

  const appearanceGroup = settingsGroup("Appearance", [
    settingsRow(
      "Theme",
      "Match your system setting or pick dark or light mode.",
      segmentedControl<ThemeMode>(
        "Theme",
        [
          { value: "system", label: "System" },
          { value: "dark", label: "Dark" },
          { value: "light", label: "Light" },
        ],
        prefs.theme,
        (theme) => updatePreferences({ theme }),
      ),
      "system dark light color appearance",
    ),
    settingsRow(
      "Grid density",
      "Adjust how many columns fit across feeds and folders.",
      segmentedControl<GridDensity>(
        "Grid density",
        [
          { value: "compact", label: "Compact" },
          { value: "default", label: "Default" },
          { value: "comfortable", label: "Comfortable" },
        ],
        prefs.density,
        (density) => updatePreferences({ density }),
      ),
      "columns masonry size layout compact comfortable",
    ),
  ]);

  const mediaGroup = settingsGroup("Media & Updates", [
    switchRow(
      "Data saver",
      "Load smaller thumbnails in grids to reduce network usage.",
      prefs.dataSaver,
      (dataSaver) => updatePreferences({ dataSaver }),
      "bandwidth thumbnails images quality",
    ),
    switchRow(
      "Check for updates automatically",
      "Look for new releases in the background when Pinit opens.",
      prefs.autoCheckUpdates,
      (autoCheckUpdates) => updatePreferences({ autoCheckUpdates }),
      "updates automatic release",
    ),
  ]);

  const shortcutsGroup = settingsGroup("Keyboard Shortcuts", [
    shortcutRow("Open Command Palette", [[mod, "K"]]),
    shortcutRow("Focus search", [["/"]]),
    shortcutRow("Open Settings", [[mod, ","]]),
    shortcutRow("Close overlay or clear selection", [["Esc"]]),
  ]);

  const section = el(
    "section",
    { className: "settings-section" },
    el("h1", { className: "settings-section-title", textContent: "General" }),
    appearanceGroup,
    mediaGroup,
    shortcutsGroup,
  );
  section.dataset.sectionId = "general";
  section.dataset.sectionTitle = "general appearance theme grid shortcuts";
  return section;
}

function downloadBlob(blob: Blob, filename: string) {
  const url = URL.createObjectURL(blob);
  const link = el("a", { href: url, download: filename });
  link.click();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}

function librarySection() {
  const exportStatus = el("span", { className: "settings-inline-status" });
  const exportBtn = button("Export JSON", Download, async () => {
    exportBtn.disabled = true;
    exportStatus.textContent = "Exporting…";
    try {
      const response = await fetch("/api/backup/export");
      if (!response.ok) throw new Error(`Export failed (${response.status})`);
      const blob = await response.blob();
      const date = new Date().toISOString().slice(0, 10);
      downloadBlob(blob, `pinit-backup-${date}.json`);
      exportStatus.textContent = "Backup downloaded";
      toast("Library backup exported");
    } catch (error) {
      const msg = error instanceof Error ? error.message : String(error);
      exportStatus.textContent = msg;
      toastError(error);
    } finally {
      exportBtn.disabled = false;
    }
  }, { className: "button secondary" });

  const importStatus = el("span", { className: "settings-inline-status" });
  const fileInput = el("input", { type: "file", accept: "application/json,.json", hidden: true });
  const importBtn = button("Import JSON", Upload, () => fileInput.click(), { className: "button secondary" });

  fileInput.addEventListener("change", async () => {
    const file = fileInput.files?.[0];
    fileInput.value = "";
    if (!file) return;
    const confirmed = await confirmDialog({
      title: "Import library backup?",
      message: `Importing "${file.name}" will merge or replace saved folders and pins in your library.`,
      confirmText: "Import",
    });
    if (!confirmed) return;
    importBtn.disabled = true;
    importStatus.textContent = "Importing…";
    try {
      const text = await file.text();
      const response = await fetch("/api/backup/import", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: text,
      });
      if (!response.ok) {
        const data = await response.json().catch(() => null);
        throw new Error(data?.error || `Import failed (${response.status})`);
      }
      await reloadLibrary();
      importStatus.textContent = "Library restored";
      toast("Library backup imported");
    } catch (error) {
      const msg = error instanceof Error ? error.message : String(error);
      importStatus.textContent = msg;
      toastError(error);
    } finally {
      importBtn.disabled = false;
    }
  });

  const cacheStatus = el("span", { className: "settings-inline-status" });
  const clearCacheBtn = button("Clear cache", Trash2, async () => {
    const confirmed = await confirmDialog({
      title: "Clear local cache?",
      message: "Clears cached images, recent searches, and sidebar state on this device. Your saved pins stay intact.",
      confirmText: "Clear cache",
      danger: true,
    });
    if (!confirmed) return;
    clearCacheBtn.disabled = true;
    cacheStatus.textContent = "Clearing…";
    try {
      localStorage.removeItem(RECENT_KEY);
      localStorage.removeItem("expanded");
      if ("caches" in window) {
        const names = await caches.keys();
        await Promise.all(names.map((name) => caches.delete(name)));
      }
      cacheStatus.textContent = "Cache cleared";
      toast("Local cache cleared");
    } catch (error) {
      cacheStatus.textContent = "Could not clear cache";
      toastError(error);
    } finally {
      clearCacheBtn.disabled = false;
    }
  }, { className: "button secondary" });

  const resetBtn = button("Reset", RotateCcw, async () => {
    const confirmed = await confirmDialog({
      title: "Reset preferences?",
      message: "Restores theme, grid density, and data saver settings to their defaults.",
      confirmText: "Reset",
      danger: true,
    });
    if (!confirmed) return;
    resetPreferences();
    toast("Preferences reset to defaults");
  }, { className: "button secondary" });

  const reportBtn = button("Report a problem", Bug, () => {
    openReportProblemDialog().catch(toastError);
  }, { className: "button secondary" });

  const backupGroup = settingsGroup("Backup & Restore", [
    settingsRow(
      "Export library",
      "Download your folders and saved pins as a single backup file.",
      el("div", { className: "settings-control-stack" }, exportStatus, exportBtn),
      "backup export download json save",
    ),
    settingsRow(
      "Import library",
      "Restore folders and saved pins from a previously exported backup file.",
      el("div", { className: "settings-control-stack" }, importStatus, importBtn, fileInput),
      "backup import restore json upload",
    ),
  ]);

  const storageGroup = settingsGroup("Storage & Support", [
    settingsRow(
      "Clear local cache",
      "Remove cached thumbnails and recent searches on this browser.",
      el("div", { className: "settings-control-stack" }, cacheStatus, clearCacheBtn),
      "cache storage clear history",
    ),
    settingsRow(
      "Reset preferences",
      "Return appearance and media preferences to defaults.",
      resetBtn,
      "reset defaults preferences",
    ),
    settingsRow(
      "Report a problem",
      "Inspect and share a privacy-safe diagnostics snapshot.",
      reportBtn,
      "bug diagnostics logs support report problem",
    ),
  ]);

  const section = el(
    "section",
    { className: "settings-section" },
    el("h1", { className: "settings-section-title", textContent: "Library & Data" }),
    backupGroup,
    storageGroup,
  );
  section.dataset.sectionId = "library";
  section.dataset.sectionTitle = "library data backup export import cache storage report problem";
  return section;
}

function updatesSection() {
  const { status, checking, applying, error } = updateState();
  const channel: UpdateChannel = status?.channel ?? "stable";
  const currentVersion = status ? versionText(status.server.version, status.server.commit) : "Checking version…";

  const hero = el(
    "div",
    { className: "about-hero" },
    el("img", { src: "./icon.svg", width: 48, height: 48, alt: "Pinit", className: "about-hero-icon" }),
    el(
      "div",
      { className: "about-hero-meta" },
      el("strong", { className: "about-hero-name", textContent: "Pinit" }),
      el("span", { className: "about-hero-version", textContent: currentVersion }),
    ),
  );
  hero.dataset.search = "about pinit version build commit";

  const statusText = applying
    ? "Installing update and restarting…"
    : error
      ? error
      : !status && checking
        ? "Checking for updates…"
        : status?.error
          ? status.error
          : status?.server.updateAvailable && status.latest
            ? `Update available: ${versionText(status.latest.version, status.latest.commit)}`
            : status
              ? "Up to date"
              : "Check for the latest release";

  const checkBtn = button(checking ? "Checking…" : "Check now", RefreshCw, () => {
    void checkForUpdates({ channel, force: true });
  }, { className: "button secondary" });
  checkBtn.disabled = checking || applying;
  checkBtn.classList.toggle("spinning", checking);

  const actionControls = el("div", { className: "settings-control-stack" }, checkBtn);
  if (status?.server.updateAvailable) {
    const updateBtn = button(applying ? "Updating…" : "Update now", Download, () => {
      void applyUpdate();
    }, { className: "button primary" });
    updateBtn.disabled = checking || applying;
    actionControls.append(updateBtn);
  }

  const aboutRows: HTMLElement[] = [
    hero,
    settingsRow(
      "Release channel",
      "Choose Stable for tested builds or Nightly for the newest changes.",
      segmentedControl<UpdateChannel>(
        "Release channel",
        [
          { value: "stable", label: "Stable" },
          { value: "nightly", label: "Nightly" },
        ],
        channel,
        (next) => void changeUpdateChannel(next),
        checking || applying,
      ),
      "channel stable nightly beta updates",
    ),
    settingsRow("Update status", statusText, actionControls, "update check install version"),
  ];

  if (status?.latest?.notes) {
    const notesBlock = el(
      "div",
      { className: "settings-row stacked" },
      el("span", { className: "settings-row-title", textContent: "Release notes" }),
      el("pre", { className: "update-notes", textContent: status.latest.notes.trim() }),
    );
    notesBlock.dataset.search = `release notes changelog ${status.latest.notes}`.toLowerCase();
    aboutRows.push(notesBlock);
  }

  const apk = latestApkInfo();
  if (apk) {
    const shaRowParts: HTMLElement[] = [apkDownloadLink(apk)];
    if (apk.sha256) {
      shaRowParts.push(el("span", { className: "settings-hash", textContent: `SHA-256: ${apk.sha256}` }));
    }
    const apkRow = el(
      "div",
      { className: "settings-row stacked" },
      el(
        "div",
        { className: "settings-label" },
        el("span", { className: "settings-row-title", textContent: "Android app" }),
        el("span", { className: "settings-row-desc", textContent: "Download the latest Android package directly from your server." }),
      ),
      el("div", { className: "settings-apk-block" }, ...shaRowParts),
    );
    apkRow.dataset.search = "android apk download mobile sha256 checksum";
    aboutRows.push(apkRow);
  }

  const copyDiagBtn = button("Copy diagnostics", Copy, () => {
    copyDiagnostics().catch(toastError);
  }, { className: "button secondary" });

  const reportBtn = button("Report a problem", Bug, () => {
    openReportProblemDialog().catch(toastError);
  }, { className: "button secondary" });

  const diagGroup = settingsGroup("Diagnostics", [
    settingsRow(
      "Diagnostics snapshot",
      "Copy or review redacted version and log details for troubleshooting.",
      el("div", { className: "settings-control-stack" }, copyDiagBtn, reportBtn),
      "diagnostics logs copy report bug support",
    ),
  ]);

  const section = el(
    "section",
    { className: "settings-section" },
    el("h1", { className: "settings-section-title", textContent: "About & Updates" }),
    settingsGroup("About", aboutRows),
    diagGroup,
  );
  section.dataset.sectionId = "updates";
  section.dataset.sectionTitle = "about updates version channel stable nightly android apk sha256 diagnostics";
  return section;
}

function generalSummary() {
  const prefs = preferences();
  const themeLabel = prefs.theme === "system" ? `System (${resolvedTheme() === "light" ? "Light" : "Dark"})` : prefs.theme === "light" ? "Light" : "Dark";
  const densityLabel = prefs.density === "compact" ? "Compact" : prefs.density === "comfortable" ? "Comfortable" : "Default";
  return `${themeLabel} · ${densityLabel}`;
}

function librarySummary() {
  const folders = state.library.folders.length;
  const pins = Object.keys(state.library.pins).length;
  if (!folders && !pins) return "Export & import backups";
  return `${plural(folders, "folder")} · ${plural(pins, "pin")}`;
}

function updatesSummary() {
  const { status } = updateState();
  if (!status) return "Check for updates";
  const label = status.server.updateAvailable ? "Update available" : "Up to date";
  return `${status.server.version} · ${label}`;
}

function mobileIndexRow(
  iconNode: IconNode,
  title: string,
  summary: string,
  onClick: () => void,
  showBadge = false,
) {
  const row = el(
    "button",
    { className: "settings-index-row", type: "button" },
    icon(iconNode),
    el(
      "div",
      { className: "settings-index-text" },
      el("span", { className: "settings-row-title", textContent: title }),
      el("span", { className: "settings-row-desc", textContent: summary }),
    ),
    showBadge ? el("span", { className: "update-dot", ariaLabel: "Update available" }) : "",
    icon(ChevronRight),
  );
  row.addEventListener("click", onClick);
  return row;
}

function renderMobileIndex(container: HTMLElement) {
  const back = button("Back", ArrowLeft, () => exitSettings(), { className: "icon-button", iconOnly: true });
  const header = el("div", { className: "settings-mobile-head" }, back, el("h1", { className: "settings-mobile-title", textContent: "Settings" }));

  const openSection = (id: SettingsSectionId) => {
    indexScrollY = window.scrollY;
    location.hash = `#/settings/${id}`;
  };

  const body = el(
    "div",
    { className: "settings-mobile-index" },
    settingsGroup("General", [
      mobileIndexRow(SlidersHorizontal, "Appearance & Layout", generalSummary(), () => openSection("general")),
      mobileIndexRow(Keyboard, "Keyboard Shortcuts", "Command Palette, search, navigation", () => openSection("general")),
    ]),
    settingsGroup("Library & Data", [
      mobileIndexRow(Database, "Backup & Storage", librarySummary(), () => openSection("library")),
      mobileIndexRow(Bug, "Report a problem", "Copy or download diagnostics", () => {
        openReportProblemDialog().catch(toastError);
      }),
    ]),
    settingsGroup("About & Updates", [
      mobileIndexRow(Info, "About Pinit", updatesSummary(), () => openSection("updates"), hasAvailableUpdate()),
    ]),
  );

  container.replaceChildren(el("div", { className: "settings-mobile-shell" }, header, body));
  requestAnimationFrame(() => window.scrollTo(0, indexScrollY));
}

function renderMobileSubpage(container: HTMLElement, sectionId: SettingsSectionId) {
  const back = button("Back to Settings", ArrowLeft, () => {
    location.hash = "#/settings";
  }, { className: "icon-button", iconOnly: true });
  const title = NAV_ITEMS.find((item) => item.id === sectionId)?.label ?? "Settings";
  const header = el("div", { className: "settings-mobile-head" }, back, el("h1", { className: "settings-mobile-title", textContent: title }));

  const section = sectionId === "general" ? generalSection() : sectionId === "library" ? librarySection() : updatesSection();
  const content = el("div", { className: "settings-mobile-subpage" }, section);
  container.replaceChildren(el("div", { className: "settings-mobile-shell" }, header, content));
}

function applySearchFilter(queryText: string, sections: HTMLElement[], activeId: SettingsSectionId, emptyNode: HTMLElement) {
  const words = queryText.trim().toLowerCase().split(/\s+/).filter(Boolean);
  if (!words.length) {
    emptyNode.hidden = true;
    for (const section of sections) {
      section.hidden = section.dataset.sectionId !== activeId;
      for (const group of section.querySelectorAll<HTMLElement>(".settings-group")) group.hidden = false;
      for (const row of section.querySelectorAll<HTMLElement>(".settings-row, .about-hero")) row.hidden = false;
    }
    return;
  }

  let matchedCount = 0;
  for (const section of sections) {
    const sectionText = section.dataset.sectionTitle ?? "";
    let sectionHasMatch = false;
    for (const group of section.querySelectorAll<HTMLElement>(".settings-group")) {
      const groupText = group.dataset.groupTitle ?? "";
      let groupHasMatch = false;
      for (const row of group.querySelectorAll<HTMLElement>(".settings-row, .about-hero")) {
        const haystack = `${sectionText} ${groupText} ${row.dataset.search ?? row.textContent ?? ""}`.toLowerCase();
        const matches = words.every((word) => haystack.includes(word));
        row.hidden = !matches;
        if (matches) {
          groupHasMatch = true;
          matchedCount++;
        }
      }
      group.hidden = !groupHasMatch;
      if (groupHasMatch) sectionHasMatch = true;
    }
    section.hidden = !sectionHasMatch;
  }
  emptyNode.hidden = matchedCount > 0;
}

function renderDesktopSettings(container: HTMLElement, activeId: SettingsSectionId) {
  const prevQuery = activeSearchInput?.value ?? "";
  const backBtn = button("Back to Pinit", ArrowLeft, () => exitSettings(), { className: "settings-back" });
  const searchInput = el("input", {
    type: "search",
    placeholder: "Search settings…",
    ariaLabel: "Search settings",
    value: prevQuery,
  });
  activeSearchInput = searchInput;
  const searchBox = el("div", { className: "search settings-search" }, icon(Search), searchInput);

  const nav = el("nav", { className: "settings-rail-nav", ariaLabel: "Settings sections" });
  let lastCluster = NAV_ITEMS[0]?.cluster ?? 0;
  for (const item of NAV_ITEMS) {
    if (item.cluster !== lastCluster) {
      nav.append(el("div", { className: "rail-divider", role: "separator" }));
      lastCluster = item.cluster;
    }
    const link = el(
      "a",
      {
        className: item.id === activeId ? "nav-link active" : "nav-link",
        href: `#/settings/${item.id}`,
      },
      icon(item.iconNode),
      el("span", { className: "name", textContent: item.label }),
      item.id === "updates" && hasAvailableUpdate() ? el("span", { className: "update-dot", ariaLabel: "Update available" }) : "",
    );
    link.addEventListener("click", () => {
      if (searchInput.value) {
        searchInput.value = "";
        applySearchFilter("", sections, item.id, emptyNode);
      }
    });
    nav.append(link);
  }

  const rail = el(
    "aside",
    { className: "settings-rail" },
    el("div", { className: "settings-rail-top" }, backBtn, el("div", { className: "settings-rail-title", textContent: "Settings" })),
    searchBox,
    nav,
  );

  const sections = [generalSection(), librarySection(), updatesSection()];
  const emptyNode = el(
    "div",
    { className: "empty-state settings-search-empty", hidden: true },
    el("h2", { textContent: "No matching settings" }),
    el("p", { textContent: 'Try a shorter or different word, like "theme", "backup", or "updates".' }),
  );
  const pane = el("div", { className: "settings-pane" }, el("div", { className: "settings-pane-inner" }, ...sections, emptyNode));

  searchInput.addEventListener("input", () => applySearchFilter(searchInput.value, sections, activeId, emptyNode));
  applySearchFilter(searchInput.value, sections, activeId, emptyNode);

  container.replaceChildren(el("div", { className: "settings-shell" }, rail, pane));
}

function clearSettingsSearch() {
  if (!activeSearchInput || !activeSearchInput.value) return false;
  activeSearchInput.value = "";
  activeSearchInput.dispatchEvent(new Event("input"));
  return true;
}

function showSettings(arg: string) {
  const container = document.getElementById("view");
  if (!container) return;

  const requested = normalizeSection(arg);
  const desktopSection: SettingsSectionId = requested ?? "general";
  const host = el("div", { className: "settings-host" });
  container.replaceChildren(host);

  document.body.classList.add("in-settings");
  document.title = "Settings · pinit";

  const render = () => {
    if (MOBILE_MEDIA.matches) {
      activeSearchInput = null;
      if (requested) renderMobileSubpage(host, requested);
      else renderMobileIndex(host);
    } else {
      renderDesktopSettings(host, desktopSection);
    }
  };

  render();

  if (!updateState().status && !updateState().checking) {
    void checkForUpdates({ force: false });
  }

  const unsubPrefs = onPreferencesChange(render);
  const unsubUpdates = onUpdateChange(render);
  const onViewportChange = () => render();
  MOBILE_MEDIA.addEventListener("change", onViewportChange);

  onPageLifecycle(host, {
    pause: () => {
      document.body.classList.remove("in-settings");
    },
    resume: () => {
      document.body.classList.add("in-settings");
      render();
    },
    dispose: () => {
      document.body.classList.remove("in-settings");
      activeSearchInput = null;
      unsubPrefs();
      unsubUpdates();
      MOBILE_MEDIA.removeEventListener("change", onViewportChange);
    },
  });
}

export { clearSettingsSearch, exitSettings, rememberNonSettingsRoute, showSettings };
