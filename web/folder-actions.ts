import { Archive, FolderInput, FolderOpen, FolderPlus, Pencil, Trash2 } from "lucide";
import { isUpload, type ImportUrlResult, type Pin } from "../shared/types.ts";
import { api } from "./api.ts";
import { openBackup } from "./backup.ts";
import { confirmDialog, promptDialog } from "./dom.ts";
import { openFolderPicker } from "./folder-picker.ts";
import { addPins, createFolder, deleteFolder, moveFolder, movePins, reloadLibrary, renameFolder } from "./library.ts";
import type { MenuItem } from "./menu.ts";
import { expand, findFolder, folderTreeCount, folderTreePins, plural } from "./state.ts";
import { toast, toastError } from "./toast.ts";

export type DragItem = { kind: "folder"; id: string } | { kind: "pins"; pins: Pin[]; fromFolderId: string | null };

const DRAG_TYPE = "application/x-pinit";

export async function promptImportUrl(folderId?: string) {
  const raw = await promptDialog({
    title: "Import from URL",
    label: "URL",
    placeholder: "Pinterest board/pin URL, image URL, or webpage…",
    confirmText: "Import",
  });
  const url = raw?.trim();
  if (!url) return;
  toast("Importing…");
  const result = await api<ImportUrlResult>("/api/import-url", {
    method: "POST",
    body: folderId ? { url, folderId } : { url },
  });
  await reloadLibrary();
  const where = result.folderName ? ` into ${result.folderName}` : "";
  toast(`Imported ${plural(result.imported, "pin")}${where}`);
  if (!folderId && result.folderId) {
    location.hash = `#/folder/${result.folderId}`;
  }
}

export async function promptNewFolder(parentId: string | null) {
  const raw = await promptDialog({
    title: parentId ? "New folder inside" : "New folder",
    label: "Folder name",
    placeholder: "Folder name",
    confirmText: "Create",
  });
  const name = raw?.trim();
  if (!name) return;
  const folder = await createFolder(name, parentId);
  if (parentId) expand(parentId);
  toast(`Made "${folder.name}"`);
}

export async function promptRename(id: string) {
  const current = findFolder(id)?.name ?? "";
  const raw = await promptDialog({
    title: "Rename folder",
    label: "Folder name",
    defaultValue: current,
    confirmText: "Rename",
  });
  const name = raw?.trim();
  if (!name || name === current) return;
  await renameFolder(id, name);
}

async function confirmDelete(id: string) {
  const folder = findFolder(id);
  if (!folder) return;
  const count = folderTreeCount(id);
  const uploads = folderTreePins(id).some(isUpload) ? " Uploaded images that aren't in another folder are deleted." : "";
  const confirmed = await confirmDialog({
    title: `Delete "${folder.name}"?`,
    message: `Everything inside it (${plural(count, "pin")}) will be removed from pinit. Pins stay on Pinterest.${uploads}`,
    confirmText: "Delete",
    danger: true,
  });
  if (!confirmed) return;
  await deleteFolder(id);
  if (location.hash.startsWith(`#/folder/${id}`)) {
    location.hash = folder.parentId ? `#/folder/${folder.parentId}` : "#/folders";
  }
}

function chooseNewParent(id: string) {
  openFolderPicker({ title: `Move "${findFolder(id)?.name}" into…`, hideFolderId: id, allowTopLevel: true }, async (parentId) => {
    await moveFolder(id, parentId);
    if (parentId) expand(parentId);
  });
}

export function folderMenu(id: string): MenuItem[] {
  return [
    { label: "Open", icon: FolderOpen, run: () => (location.hash = `#/folder/${id}`) },
    { label: "New folder inside", icon: FolderPlus, run: () => promptNewFolder(id) },
    { label: "Rename", icon: Pencil, run: () => promptRename(id) },
    { label: "Move to…", icon: FolderInput, run: () => chooseNewParent(id) },
    { label: "Back up to this PC…", icon: Archive, run: () => openBackup(id) },
    { label: "Delete", icon: Trash2, danger: true, run: () => confirmDelete(id) },
  ];
}

export function makeDraggable(node: HTMLElement, item: () => DragItem) {
  node.draggable = true;
  node.addEventListener("dragstart", (event) => event.dataTransfer?.setData(DRAG_TYPE, JSON.stringify(item())));
}

async function drop(item: DragItem, folderId: string | null) {
  if (item.kind === "folder") {
    if (item.id !== folderId) await moveFolder(item.id, folderId);
  } else if (folderId && item.fromFolderId) {
    await movePins(item.pins.map((pin) => pin.id), item.fromFolderId, folderId);
  } else if (folderId) {
    await addPins(item.pins, folderId);
  }
}

export function makeDropTarget(node: HTMLElement, folderId: string | null) {
  node.addEventListener("dragover", (event) => {
    if (!event.dataTransfer?.types.includes(DRAG_TYPE)) return;
    event.preventDefault();
    node.classList.add("drop-target");
  });
  node.addEventListener("dragleave", () => node.classList.remove("drop-target"));
  node.addEventListener("drop", (event) => {
    event.preventDefault();
    event.stopPropagation();
    node.classList.remove("drop-target");
    const data = event.dataTransfer?.getData(DRAG_TYPE);
    if (data) drop(JSON.parse(data), folderId).catch(toastError);
  });
}
