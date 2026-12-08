import {
  Bug,
  Download,
  Folder,
  FolderPlus,
  House,
  Image,
  LayoutGrid,
  Moon,
  RefreshCw,
  Search,
  Settings,
  Sun,
  type IconNode,
} from "lucide";
import { $, el, icon } from "./dom.ts";
import { openReportProblemDialog } from "./diagnostics.ts";
import { promptNewFolder } from "./folder-actions.ts";
import { openPin } from "./pins.ts";
import { resolvedTheme, toggleTheme } from "./preferences.ts";
import { folderPath, searchLibrary, state } from "./state.ts";
import { toast, toastError } from "./toast.ts";
import { checkForUpdates } from "./updates.ts";

interface PaletteItem {
  id: string;
  label: string;
  meta?: string;
  keywords: string;
  iconNode: IconNode;
  run: () => void | Promise<void>;
}

const MAX_RESULTS = 18;

let previousFocus: HTMLElement | null = null;
let selectedIndex = 0;
let visibleItems: PaletteItem[] = [];

function exportBackupQuick() {
  fetch("/api/backup/export")
    .then(async (response) => {
      if (!response.ok) throw new Error(`Export failed (${response.status})`);
      const blob = await response.blob();
      const url = URL.createObjectURL(blob);
      const date = new Date().toISOString().slice(0, 10);
      el("a", { href: url, download: `pinit-backup-${date}.json` }).click();
      setTimeout(() => URL.revokeObjectURL(url), 1000);
      toast("Library backup exported");
    })
    .catch(toastError);
}

function quickActions(): PaletteItem[] {
  const nextTheme = resolvedTheme() === "dark" ? "Light" : "Dark";
  return [
    {
      id: "action:new-folder",
      label: "New folder",
      meta: "Action",
      keywords: "create add folder collection",
      iconNode: FolderPlus,
      run: () => promptNewFolder(null).catch(toastError),
    },
    {
      id: "action:settings",
      label: "Open Settings",
      meta: "Settings",
      keywords: "preferences options theme appearance config",
      iconNode: Settings,
      run: () => {
        location.hash = "#/settings";
      },
    },
    {
      id: "action:theme",
      label: `Switch to ${nextTheme} theme`,
      meta: "Appearance",
      keywords: "toggle dark light theme mode",
      iconNode: nextTheme === "Light" ? Sun : Moon,
      run: () => {
        const applied = toggleTheme();
        toast(`Switched to ${applied} theme`);
      },
    },
    {
      id: "action:export",
      label: "Export library backup",
      meta: "Backup",
      keywords: "download json export save data",
      iconNode: Download,
      run: exportBackupQuick,
    },
    {
      id: "action:updates",
      label: "Check for updates",
      meta: "Updates",
      keywords: "version release nightly stable upgrade",
      iconNode: RefreshCw,
      run: () => {
        location.hash = "#/settings/updates";
        void checkForUpdates({ force: true });
      },
    },
    {
      id: "action:report",
      label: "Report a problem",
      meta: "Diagnostics",
      keywords: "bug logs support diagnostics",
      iconNode: Bug,
      run: () => openReportProblemDialog().catch(toastError),
    },
    {
      id: "nav:feed",
      label: "Go to Home",
      meta: "Navigate",
      keywords: "home feed explore",
      iconNode: House,
      run: () => {
        location.hash = "#/feed";
      },
    },
    {
      id: "nav:folders",
      label: "Go to Folders",
      meta: "Navigate",
      keywords: "folders library collections",
      iconNode: Folder,
      run: () => {
        location.hash = "#/folders";
      },
    },
    {
      id: "nav:boards",
      label: "Go to Pinterest",
      meta: "Navigate",
      keywords: "boards pinterest",
      iconNode: LayoutGrid,
      run: () => {
        location.hash = "#/boards";
      },
    },
  ];
}

function folderItems(): PaletteItem[] {
  return state.library.folders.map((folder) => {
    const full = folderPath(folder.id) || folder.name;
    return {
      id: `folder:${folder.id}`,
      label: folder.name,
      meta: full !== folder.name ? full : "Folder",
      keywords: `folder ${full}`,
      iconNode: Folder,
      run: () => {
        location.hash = `#/folder/${folder.id}`;
      },
    };
  });
}

function matchingItems(queryText: string): PaletteItem[] {
  const words = queryText.trim().toLowerCase().split(/\s+/).filter(Boolean);
  const base = [...quickActions(), ...folderItems()];
  if (!words.length) return base.slice(0, MAX_RESULTS);

  const filtered = base.filter((item) => {
    const haystack = `${item.label} ${item.meta ?? ""} ${item.keywords}`.toLowerCase();
    return words.every((word) => haystack.includes(word));
  });

  const pinMatches: PaletteItem[] = searchLibrary(queryText)
    .slice(0, 6)
    .map((pin) => ({
      id: `pin:${pin.id}`,
      label: pin.title || "Untitled pin",
      meta: "Pin",
      keywords: pin.title,
      iconNode: Image,
      run: () => openPin(pin),
    }));

  return [...filtered, ...pinMatches].slice(0, MAX_RESULTS);
}

function renderList(list: HTMLElement, dialog: HTMLDialogElement) {
  if (!visibleItems.length) {
    list.replaceChildren(el("div", { className: "palette-empty", textContent: "No matching commands, folders, or pins." }));
    return;
  }
  if (selectedIndex >= visibleItems.length) selectedIndex = 0;
  if (selectedIndex < 0) selectedIndex = visibleItems.length - 1;

  const rows = visibleItems.map((item, index) => {
    const row = el(
      "button",
      {
        className: index === selectedIndex ? "palette-item active" : "palette-item",
        type: "button",
        role: "option",
      },
      icon(item.iconNode),
      el("span", { className: "palette-item-label", textContent: item.label }),
      item.meta ? el("span", { className: "palette-item-meta", textContent: item.meta }) : "",
    );
    row.setAttribute("aria-selected", String(index === selectedIndex));
    row.addEventListener("mouseenter", () => {
      selectedIndex = index;
      updateSelection(list);
    });
    row.addEventListener("click", () => {
      dialog.close();
      void item.run();
    });
    return row;
  });
  list.replaceChildren(...rows);
}

function updateSelection(list: HTMLElement) {
  const children = list.querySelectorAll<HTMLElement>(".palette-item");
  children.forEach((child, index) => {
    const active = index === selectedIndex;
    child.classList.toggle("active", active);
    child.setAttribute("aria-selected", String(active));
    if (active) child.scrollIntoView({ block: "nearest" });
  });
}

function openPalette() {
  const dialog = $<HTMLDialogElement>("palette-dialog");
  if (dialog.open) return;
  previousFocus = document.activeElement instanceof HTMLElement ? document.activeElement : null;

  const input = el("input", {
    type: "search",
    className: "palette-input",
    placeholder: "Type a command, folder, or pin…",
    ariaLabel: "Command palette",
    autocomplete: "off",
  });
  const head = el("div", { className: "palette-head" }, icon(Search), input);
  const list = el("div", { className: "palette-list", role: "listbox" });

  selectedIndex = 0;
  visibleItems = matchingItems("");
  renderList(list, dialog);

  input.addEventListener("input", () => {
    selectedIndex = 0;
    visibleItems = matchingItems(input.value);
    renderList(list, dialog);
  });

  input.addEventListener("keydown", (event) => {
    if (event.isComposing) return;
    if (event.key === "ArrowDown") {
      event.preventDefault();
      if (!visibleItems.length) return;
      selectedIndex = (selectedIndex + 1) % visibleItems.length;
      updateSelection(list);
    } else if (event.key === "ArrowUp") {
      event.preventDefault();
      if (!visibleItems.length) return;
      selectedIndex = (selectedIndex - 1 + visibleItems.length) % visibleItems.length;
      updateSelection(list);
    } else if (event.key === "Enter") {
      event.preventDefault();
      const chosen = visibleItems[selectedIndex];
      if (!chosen) return;
      dialog.close();
      void chosen.run();
    }
  });

  dialog.replaceChildren(head, list);
  dialog.showModal();
  input.focus();
}

function setUpPalette() {
  const dialog = $<HTMLDialogElement>("palette-dialog");
  dialog.addEventListener("close", () => {
    previousFocus?.focus();
    previousFocus = null;
  });
}

export { openPalette, setUpPalette };
