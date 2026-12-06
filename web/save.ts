import { Pin as PinIcon } from "lucide";
import { isUpload, type Pin, type Placement } from "../shared/types.ts";
import { button, el } from "./dom.ts";
import { openFolderPicker, type Picker } from "./folder-picker.ts";
import { addPins, movePins, reloadLibrary, removePins, saveToPinterest } from "./library.ts";
import { plural, state } from "./state.ts";
import { toast } from "./toast.ts";

const LAST_BOARD_KEY = "saveBoard";

function boardSelect() {
  const select = document.createElement("select");
  select.id = "save-board";
  select.append(el("option", { value: "", textContent: "Only in pinit" }));
  for (const board of state.library.boards) {
    select.append(el("option", { value: board.id, textContent: board.name }));
    for (const section of board.sections) {
      select.append(el("option", { value: `${board.id}/${section.id}`, textContent: `\u2003${board.name} / ${section.title}` }));
    }
  }
  select.value = localStorage.getItem(LAST_BOARD_KEY) ?? "";
  if (select.selectedIndex < 0) select.value = "";
  select.addEventListener("change", () => localStorage.setItem(LAST_BOARD_KEY, select.value));
  return select;
}

function chosenPlace(select: HTMLSelectElement): Placement | null {
  if (!select.value) return null;
  const [boardId = "", sectionId = null] = select.value.split("/");
  return { boardId, sectionId };
}

async function pinToPinterest(pins: Pin[], place: Placement, picker: Picker) {
  const saved: Pin[] = [];
  for (const [index, pin] of pins.entries()) {
    picker.setMessage(`Saving to Pinterest ${index + 1} of ${pins.length}…`);
    saved.push(await saveToPinterest(pin, place));
  }
  return saved;
}

export function openSave(pins: Pin[]) {
  const canPin = state.me.loggedIn && state.library.boards.length > 0 && !pins.some(isUpload);
  const select = boardSelect();
  const extra = canPin
    ? [el("label", { className: "field" }, el("span", { textContent: "Pinterest board" }), select)]
    : [];

  const save = async (folderId: string | null, picker: Picker) => {
    const place = canPin ? chosenPlace(select) : null;
    const toFile = place ? await pinToPinterest(pins, place, picker) : pins;
    if (folderId) await addPins(toFile, folderId);
    const where = [place && "Pinterest", folderId && "your folder"].filter(Boolean).join(" and ");
    toast(`Saved ${plural(pins.length, "pin")} to ${where}`);
  };

  const picker = openFolderPicker(
    { title: pins.length > 1 ? `Save ${pins.length} pins` : "Save pin", extra },
    save,
  );
  if (!canPin) return;
  const pinterestOnly = button("Pinterest only", PinIcon, async () => {
    try {
      await save(null, picker);
      await reloadLibrary();
      picker.dialog.close();
    } catch (error) {
      picker.setMessage(error instanceof Error ? error.message : String(error));
    }
  });
  const showPinterestOnly = () => (pinterestOnly.hidden = !chosenPlace(select));
  select.addEventListener("change", showPinterestOnly);
  showPinterestOnly();
  picker.dialog.querySelector(".dialog-buttons")?.append(pinterestOnly);
}

export function openMove(pins: Pin[], fromFolderId: string) {
  openFolderPicker({ title: pins.length > 1 ? `Move ${pins.length} pins` : "Move pin" }, async (folderId) => {
    if (!folderId || folderId === fromFolderId) return;
    await movePins(pins.map((pin) => pin.id), fromFolderId, folderId);
    toast(`Moved ${plural(pins.length, "pin")}`);
  });
}

export async function removeFromFolder(pins: Pin[], folderId: string) {
  await removePins(pins.map((pin) => pin.id), folderId);
  await reloadLibrary();
  toast(`Removed ${plural(pins.length, "pin")} from the folder`);
}
