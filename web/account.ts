import { CircleUser, LogIn } from "lucide";
import type { Me } from "../shared/types.ts";
import { api } from "./api.ts";
import { $, button, el, icon } from "./dom.ts";
import { startSync } from "./library.ts";
import { onThisPc, state } from "./state.ts";

const LOGIN_POLL_MS = 2000;

async function waitForLogin() {
  while (!state.me.loggedIn) {
    await new Promise((resolve) => setTimeout(resolve, LOGIN_POLL_MS));
    state.me = await api<Me>("/api/me");
  }
  renderAccount();
  await startSync();
}

export function loginPrompt() {
  if (!onThisPc) return el("p", { className: "empty-note", textContent: "Log in to Pinterest in Firefox on your PC." });
  const login = button(
    "Log in to Pinterest",
    LogIn,
    () => {
      open("https://www.pinterest.com/login/", "_blank");
      login.disabled = true;
      login.replaceChildren(icon(LogIn), "Waiting for you to log in…");
      waitForLogin();
    },
    { className: "button" },
  );
  return login;
}

export function renderAccount() {
  const account = $("account");
  if (!state.me.loggedIn) return account.replaceChildren(loginPrompt());
  account.replaceChildren(icon(CircleUser), el("span", { textContent: state.me.username ?? "" }));
}
