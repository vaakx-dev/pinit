import { ImageUp } from "lucide";
import { button } from "./dom.ts";
import { reloadLibrary } from "./library.ts";
import { plural } from "./state.ts";
import { toast, toastError } from "./toast.ts";

const THUMBNAIL_WIDTH = 474;
const THUMBNAIL_QUALITY = 0.85;

async function thumbnail(bitmap: ImageBitmap) {
  const scale = Math.min(1, THUMBNAIL_WIDTH / bitmap.width);
  const canvas = document.createElement("canvas");
  canvas.width = Math.round(bitmap.width * scale);
  canvas.height = Math.round(bitmap.height * scale);
  canvas.getContext("2d")?.drawImage(bitmap, 0, 0, canvas.width, canvas.height);
  return new Promise<Blob | null>((resolve) => canvas.toBlob(resolve, "image/webp", THUMBNAIL_QUALITY));
}

async function uploadForm(file: File) {
  const bitmap = await createImageBitmap(file).catch(() => {
    throw new Error(`${file.name} isn't an image pinit can read`);
  });
  const form = new FormData();
  form.append("file", file);
  form.append("width", String(bitmap.width));
  form.append("height", String(bitmap.height));
  const small = file.type === "image/gif" ? null : await thumbnail(bitmap);
  if (small) form.append("thumbnail", small, small.type === "image/webp" ? "small.webp" : "small.png");
  bitmap.close();
  return form;
}

async function upload(file: File, folderId: string) {
  const response = await fetch(`/api/folders/${folderId}/uploads`, { method: "POST", body: await uploadForm(file) });
  if (!response.ok) throw new Error((await response.json()).error);
}

async function uploadAll(files: File[], folderId: string) {
  if (!files.length) return;
  try {
    for (const [index, file] of files.entries()) {
      toast(`Uploading ${index + 1} of ${files.length}…`, ImageUp, { persist: true });
      await upload(file, folderId);
    }
  } finally {
    await reloadLibrary();
  }
  toast(`Added ${plural(files.length, "image")}`);
}

export const uploadButton = (folderId: string) =>
  button("Upload", ImageUp, () => {
    const input = Object.assign(document.createElement("input"), { type: "file", accept: "image/*", multiple: true });
    input.addEventListener("change", () => uploadAll([...(input.files ?? [])], folderId).catch(toastError));
    input.click();
  });
