import { Archive, FolderInput, FolderOpen, FolderPlus, Pencil, Trash2 } from "lucide";
import { isUpload, type Pin } from "../shared/types.ts";
import { openBackup } from "./backup.ts";
import { openFolderPicker } from "./folder-picker.ts";
import { addPins, createFolder, deleteFolder, moveFolder, movePins, reloadLibrary, renameFolder } from "./library.ts";
import type { MenuItem } from "./menu.ts";
import { expand, findFolder, folderTreeCount, folderTreePins, plural } from "./state.ts";
import { toast, toastError } from "./toast.ts";

export type DragItem = { kind: "folder"; id: string } | { kind: "pins"; pins: Pin[]; fromFolderId: string | null };

const DRAG_TYPE = "application/x-pinit";

export async function promptNewFolder(parentId: string | null) {
  const name = prompt(parentId ? "Name of the new folder inside" : "Folder name")?.trim();
  if (!name) return;
  const folder = await createFolder(name, parentId);
  if (parentId) expand(parentId);
  await reloadLibrary();
  toast(`Made "${folder.name}"`);
}

export async function promptRename(id: string) {
  const name = prompt("Rename folder", findFolder(id)?.name)?.trim();
  if (!name) return;
  await renameFolder(id, name);
  await reloadLibrary();
}

async function confirmDelete(id: string) {
  const folder = findFolder(id);
  if (!folder) return;
  const count = folderTreeCount(id);
  const uploads = folderTreePins(id).some(isUpload) ? " Uploaded images that aren't in another folder are deleted." : "";
  const question = `Delete "${folder.name}" and everything inside it (${plural(count, "pin")})? Pins stay on Pinterest.${uploads}`;
  if (!confirm(question)) return;
  await deleteFolder(id);
  if (location.hash.startsWith(`#/folder/${id}`)) location.hash = folder.parentId ? `#/folder/${folder.parentId}` : "#/folders";
  await reloadLibrary();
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
  await reloadLibrary();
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
