import { CornerLeftUp, Folder, FolderPlus, X } from "lucide";
import { $, button, el, icon } from "./dom.ts";
import { createFolder, reloadLibrary } from "./library.ts";
import { childFolders } from "./state.ts";

export interface PickerOptions {
  title: string;
  hideFolderId?: string;
  allowTopLevel?: boolean;
  extra?: HTMLElement[];
}

export interface Picker {
  dialog: HTMLDialogElement;
  setMessage: (text: string) => void;
}

function choices(parentId: string | null, depth: number, hideId: string | undefined, onPick: (id: string) => void) {
  const rows: HTMLElement[] = [];
  for (const folder of childFolders(parentId)) {
    if (folder.id === hideId) continue;
    const row = el(
      "button",
      { className: "picker-row", type: "button" },
      icon(Folder),
      el("span", { className: "name", textContent: folder.name }),
    );
    row.style.paddingLeft = `${12 + depth * 20}px`;
    row.addEventListener("click", () => onPick(folder.id));
    rows.push(row, ...choices(folder.id, depth + 1, hideId, onPick));
  }
  return rows;
}

export function openFolderPicker(options: PickerOptions, onPick: (folderId: string | null, picker: Picker) => Promise<void>) {
  const dialog = $<HTMLDialogElement>("picker-dialog");
  const message = el("p", { className: "message", role: "status" });
  const picker = { dialog, setMessage: (text: string) => (message.textContent = text) };
  const pick = async (folderId: string | null) => {
    try {
      await onPick(folderId, picker);
      await reloadLibrary();
      dialog.close();
    } catch (error) {
      picker.setMessage(error instanceof Error ? error.message : String(error));
    }
  };

  const list = el("div", { className: "picker-list" });
  if (options.allowTopLevel) {
    const top = el("button", { className: "picker-row", type: "button" }, icon(CornerLeftUp), el("span", { textContent: "Top level" }));
    top.addEventListener("click", () => pick(null));
    list.append(top);
  }
  list.append(...choices(null, 0, options.hideFolderId, pick));
  if (!list.childElementCount) list.append(el("p", { className: "empty-note", textContent: "No folders yet. Make one below." }));

  const newFolder = button("New folder", FolderPlus, async () => {
    const name = prompt("Folder name")?.trim();
    if (name) await pick((await createFolder(name, null)).id);
  });
  dialog.replaceChildren(
    el("header", { className: "dialog-head" }, el("h2", { textContent: options.title }), closeButton(dialog)),
    ...(options.extra ?? []),
    list,
    message,
    el("div", { className: "dialog-buttons" }, newFolder),
  );
  dialog.showModal();
  return picker;
}

export const closeButton = (dialog: HTMLDialogElement) =>
  button("Close", X, () => dialog.close(), { className: "icon-button", iconOnly: true });
