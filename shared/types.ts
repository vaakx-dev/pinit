export interface Pin {
  id: string;
  title: string;
  image: string;
  smallImage: string;
  largeImage: string;
  originalImage: string;
  width: number;
  height: number;
  link: string | null;
  color: string;
}

export const UPLOAD_ID_PREFIX = "upload-";

export const isUpload = (pin: Pin) => pin.id.startsWith(UPLOAD_ID_PREFIX);

export interface Page {
  pins: Pin[];
  bookmark: string | null;
}

export interface Section {
  id: string;
  title: string;
}

export interface Board {
  id: string;
  name: string;
  sections: Section[];
}

export interface Placement {
  boardId: string;
  sectionId: string | null;
}

export interface LibraryPin extends Pin {
  folderIds: string[];
  places: Placement[];
  savedAt: number;
}

export interface Folder {
  id: string;
  name: string;
  parentId: string | null;
}

export interface Library {
  folders: Folder[];
  boards: Board[];
  pins: Record<string, LibraryPin>;
  folderPins: Record<string, string[]>;
  boardPins: Record<string, string[]>;
  sync: SyncStatus;
}

export interface SyncStatus {
  running: boolean;
  syncedAt: number | null;
  error: string | null;
}

export interface BackupStatus {
  running: boolean;
  done: number;
  total: number;
  file: string | null;
  error: string | null;
}

export interface Me {
  loggedIn: boolean;
  username?: string;
}

export interface PhoneConnection {
  url: string | null;
  qr: string | null;
}
