import { CircleUser, LogIn, RefreshCw, Settings, Smartphone } from "lucide";
import type { Me } from "../shared/types.ts";
import { api } from "./api.ts";
import { $, button, el, icon } from "./dom.ts";
import { startSync } from "./library.ts";
import { openMenu, type MenuItem } from "./menu.ts";
import { openPhoneDialog } from "./phone.ts";
import { onThisPc, state } from "./state.ts";
import { toast, toastError } from "./toast.ts";
import { hasAvailableUpdate } from "./updates.ts";

const LOGIN_POLL_MS = 2000;
const MAX_LOGIN_ERRORS = 5;

let loginController: AbortController | null = null;

function isAbortError(error: unknown) {
  return error instanceof DOMException && error.name === "AbortError";
}

function abortableDelay(ms: number, signal: AbortSignal) {
  return new Promise<void>((resolve, reject) => {
    if (signal.aborted) return reject(new DOMException("Aborted", "AbortError"));
    const timer = setTimeout(() => {
      signal.removeEventListener("abort", onAbort);
      resolve();
    }, ms);
    const onAbort = () => {
      clearTimeout(timer);
      reject(new DOMException("Aborted", "AbortError"));
    };
    signal.addEventListener("abort", onAbort, { once: true });
  });
}

function cancelLoginWait() {
  loginController?.abort();
  loginController = null;
}

async function waitForLogin(signal?: AbortSignal) {
  cancelLoginWait();
  const controller = new AbortController();
  loginController = controller;
  const activeSignal = signal ? AbortSignal.any([controller.signal, signal]) : controller.signal;
  let errors = 0;

  try {
    while (!state.me.loggedIn) {
      await abortableDelay(LOGIN_POLL_MS, activeSignal);
      try {
        state.me = await api<Me>("/api/me", { signal: activeSignal });
        errors = 0;
      } catch (error) {
        if (isAbortError(error)) throw error;
        errors++;
        if (errors >= MAX_LOGIN_ERRORS) throw error;
      }
    }
    renderAccount();
    await startSync();
  } catch (error) {
    if (!isAbortError(error)) {
      toastError(error);
      renderAccount();
    }
  } finally {
    if (loginController === controller) loginController = null;
  }
}

function loginPrompt() {
  if (!onThisPc) {
    return el("p", { className: "empty-note", textContent: "Log in to Pinterest in Firefox on your PC." });
  }
  const login = button(
    "Log in to Pinterest",
    LogIn,
    () => {
      open("https://www.pinterest.com/login/", "_blank");
      login.disabled = true;
      login.replaceChildren(icon(LogIn), el("span", { textContent: "Waiting for login…" }));
      void waitForLogin();
    },
    { className: "button secondary" },
  );
  return login;
}

function mobileAccountMenu(): MenuItem[] {
  const items: MenuItem[] = [];
  if (state.me.loggedIn) {
    items.push({
      label: state.sync.running ? "Syncing with Pinterest…" : "Sync with Pinterest",
      icon: RefreshCw,
      run: () => startSync(),
    });
  } else if (onThisPc) {
    items.push({
      label: "Log in to Pinterest",
      icon: LogIn,
      run: () => {
        open("https://www.pinterest.com/login/", "_blank");
        void waitForLogin();
      },
    });
  }
  if (onThisPc) {
    items.push({
      label: "Open on your phone",
      icon: Smartphone,
      run: () => openPhoneDialog(),
    });
  }
  items.push({
    label: hasAvailableUpdate() ? "Settings (update available)" : "Settings",
    icon: Settings,
    run: () => {
      location.hash = "#/settings";
    },
  });
  return items;
}

function renderMobileStatus() {
  const slot = document.getElementById("mobile-status");
  if (!slot) return;
  const { running, error } = state.sync;
  const label = state.me.loggedIn
    ? running
      ? "Syncing"
      : error
        ? "Sync error"
        : state.me.username || "Account"
    : "Log in";
  const glyph = running ? RefreshCw : state.me.loggedIn ? CircleUser : LogIn;
  const pill = button(
    label,
    glyph,
    (event) => {
      const items = mobileAccountMenu();
      if (!items.length) {
        toastError("Log in to Pinterest in Firefox on your PC.");
        return;
      }
      const box = (event.currentTarget as HTMLElement).getBoundingClientRect();
      const title = state.me.loggedIn ? `@${state.me.username ?? "Pinterest"}` : "Account";
      openMenu(items, box.right - 220, box.bottom + 6, title);
    },
    { className: "mobile-status-pill" },
  );
  if (hasAvailableUpdate()) pill.append(el("span", { className: "update-dot", ariaLabel: "Update available" }));
  pill.classList.toggle("spinning", running);
  pill.classList.toggle("has-error", Boolean(error));
  pill.classList.toggle("logged-out", !state.me.loggedIn);
  slot.replaceChildren(pill);
}

function footerAccountButton() {
  if (!state.me.loggedIn) {
    if (!onThisPc) {
      const msg = "Log in to Pinterest in Firefox on your PC.";
      return button(msg, LogIn, () => toast(msg, LogIn), {
        className: "icon-button footer-action",
        iconOnly: true,
      });
    }
    const waiting = Boolean(loginController);
    const label = waiting ? "Waiting for login…" : "Log in to Pinterest";
    const login = button(
      label,
      waiting ? RefreshCw : LogIn,
      () => {
        open("https://www.pinterest.com/login/", "_blank");
        void waitForLogin();
        renderAccount();
      },
      { className: waiting ? "icon-button footer-action spinning" : "icon-button footer-action", iconOnly: true },
    );
    login.disabled = waiting;
    return login;
  }

  const username = state.me.username ?? "";
  const handle = username ? `@${username}` : "Account";
  const accountBtn = button(
    username ? `Account (${handle})` : "Account",
    CircleUser,
    (event) => {
      const box = (event.currentTarget as HTMLElement).getBoundingClientRect();
      const items: MenuItem[] = [
        {
          label: state.sync.running ? "Syncing with Pinterest…" : "Sync with Pinterest",
          icon: RefreshCw,
          run: () => startSync(),
        },
      ];
      openMenu(items, box.left, box.top - 72, handle);
    },
    { className: "icon-button footer-action", iconOnly: true },
  );
  accountBtn.title = handle;
  return accountBtn;
}

function renderAccount() {
  $("account").replaceChildren(footerAccountButton());
  renderMobileStatus();
}

export { cancelLoginWait, loginPrompt, renderAccount, renderMobileStatus, waitForLogin };
