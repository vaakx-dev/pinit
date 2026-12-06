import { mkdir, mkdtemp, rm } from "node:fs/promises";
import os from "node:os";
import path from "node:path";
import type { BackupStatus, Folder, LibraryPin } from "../shared/types.ts";
import { HttpError } from "./http-error.ts";
import { getLibrary } from "./library.ts";
import { UPLOADS_URL, uploadFile } from "./paths.ts";

const PARALLEL_DOWNLOADS = 6;
const SEVEN_ZIP_PATHS = ["C:/Program Files/7-Zip/7z.exe", "C:/Program Files (x86)/7-Zip/7z.exe"];

interface Download {
  url: string;
  file: string;
}

export const backupStatus: BackupStatus = { running: false, done: 0, total: 0, file: null, error: null };

const safeName = (text: string) => text.replace(/[<>:"/\\|?*\u0000-\u001f]/g, "").trim().slice(0, 60);

function sevenZip() {
  const found = Bun.which("7z") ?? SEVEN_ZIP_PATHS.find((candidate) => Bun.file(candidate).size > 0);
  if (!found) throw new HttpError(500, "Install 7-Zip from 7-zip.org to make backups");
  return found;
}

function picturesDir() {
  const result = Bun.spawnSync(["powershell", "-NoProfile", "-Command", "[Environment]::GetFolderPath('MyPictures')"]);
  return result.stdout.toString().trim() || path.join(os.homedir(), "Pictures");
}

function plannedDownloads(rootId: string, fullQuality: boolean) {
  const { folders, pins } = getLibrary();
  const downloads: Download[] = [];
  const visit = (folder: Folder, dir: string) => {
    const inFolder = Object.values(pins).filter((pin) => pin.folderIds.includes(folder.id));
    for (const pin of inFolder) downloads.push(downloadFor(pin, dir, fullQuality));
    for (const child of folders.filter((candidate) => candidate.parentId === folder.id)) {
      visit(child, path.join(dir, safeName(child.name) || child.id));
    }
  };
  const root = folders.find((folder) => folder.id === rootId);
  if (!root) throw new HttpError(404, "That folder no longer exists");
  visit(root, "");
  return { root, downloads };
}

function downloadFor(pin: LibraryPin, dir: string, fullQuality: boolean): Download {
  const url = fullQuality ? pin.originalImage : pin.largeImage;
  const extension = path.extname(url.split("?")[0] ?? "") || ".jpg";
  const name = [safeName(pin.title), pin.id].filter(Boolean).join(" - ");
  return { url, file: path.join(dir, `${name}${extension}`) };
}

async function fetchImage(url: string): Promise<Blob | null> {
  if (url.startsWith(UPLOADS_URL)) {
    const file = Bun.file(uploadFile(url));
    return (await file.exists()) ? file : null;
  }
  const response = await fetch(url);
  return response.ok ? response.blob() : null;
}

async function download({ url, file }: Download, into: string) {
  const image = await fetchImage(url);
  if (!image) return;
  const target = path.join(into, file);
  await mkdir(path.dirname(target), { recursive: true });
  await Bun.write(target, image);
}

async function downloadAll(downloads: Download[], into: string) {
  const queue = [...downloads];
  const worker = async () => {
    for (let next = queue.shift(); next; next = queue.shift()) {
      await download(next, into);
      backupStatus.done++;
    }
  };
  await Promise.all(Array.from({ length: PARALLEL_DOWNLOADS }, worker));
}

async function pack(sourceDir: string, archive: string, tool: string) {
  await mkdir(path.dirname(archive), { recursive: true });
  const zip = Bun.spawn([tool, "a", "-t7z", "-mx=3", archive, "."], { cwd: sourceDir, stdout: "ignore", stderr: "pipe" });
  if ((await zip.exited) !== 0) throw new Error(`7-Zip failed: ${await new Response(zip.stderr).text()}`);
}

async function run(folderId: string, fullQuality: boolean, tool: string) {
  const { root, downloads } = plannedDownloads(folderId, fullQuality);
  Object.assign(backupStatus, { done: 0, total: downloads.length });
  const workDir = await mkdtemp(path.join(os.tmpdir(), "pinit-backup-"));
  try {
    await downloadAll(downloads, workDir);
    const stamp = new Date().toISOString().slice(0, 16).replace(/[T:]/g, "-");
    const quality = fullQuality ? "full" : "small";
    const archive = path.join(picturesDir(), "pinit backups", `${safeName(root.name) || "folder"} ${stamp} ${quality}.7z`);
    await pack(workDir, archive, tool);
    backupStatus.file = archive;
  } finally {
    await rm(workDir, { recursive: true, force: true });
  }
}

export function startBackup(folderId: string, fullQuality: boolean) {
  if (backupStatus.running) throw new HttpError(409, "A backup is already running");
  const tool = sevenZip();
  Object.assign(backupStatus, { running: true, done: 0, total: 0, file: null, error: null });
  run(folderId, fullQuality, tool)
    .catch((error) => (backupStatus.error = error instanceof Error ? error.message : String(error)))
    .finally(() => (backupStatus.running = false));
}
