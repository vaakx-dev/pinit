import { Smartphone, X } from "lucide";
import type { PhoneConnection } from "../shared/types.ts";
import { api } from "./api.ts";
import { $, button, el, icon } from "./dom.ts";
import { toastError } from "./toast.ts";
import { apkDownloadLink, latestApkInfo } from "./updates.ts";

function addressRow(label: string, value: string) {
  return el(
    "div",
    { className: "phone-address" },
    el("span", { className: "phone-address-label", textContent: label }),
    el("p", { className: "address", textContent: value }),
  );
}

async function openPhoneDialog() {
  const dialog = $<HTMLDialogElement>("phone-dialog");
  const close = button("Close", X, () => dialog.close(), { className: "icon-button", iconOnly: true });
  const head = (title: string) => el("div", { className: "dialog-head" }, el("h2", { textContent: title }), close);
  const info = await api<PhoneConnection>("/api/connect");
  const primaryUrl = info.httpsUrl || info.url;

  if (!primaryUrl || !info.qr) {
    dialog.replaceChildren(
      head("Tailscale isn't running"),
      el("p", {
        className: "dialog-note",
        textContent:
          "Install Tailscale from tailscale.com on this PC and your phone, sign in to the same account on both, then open this again.",
      }),
    );
  } else {
    const code = el("div", { className: "qr" });
    code.innerHTML = info.qr;
    const rows: HTMLElement[] = [addressRow(info.httpsUrl ? "HTTPS address" : "Address", primaryUrl)];
    if (info.magicDns && info.magicDns !== primaryUrl) rows.push(addressRow("MagicDNS", info.magicDns));
    if (info.httpsUrl && info.url && info.url !== info.httpsUrl) rows.push(addressRow("Direct address", info.url));
    const pwaTip = el("p", {
      className: "pwa-tip",
      textContent: "Tip: Open in Safari or Chrome and tap Share → Add to Home Screen to install Pinit as an app.",
    });
    const apk = latestApkInfo();
    const content: HTMLElement[] = [
      head("Open on your phone"),
      code,
      el("p", { className: "dialog-note", textContent: "Scan with Tailscale enabled on your phone, or enter:" }),
      ...rows,
    ];
    if (apk) content.push(apkDownloadLink(apk));
    content.push(pwaTip);
    dialog.replaceChildren(...content);
  }
  dialog.showModal();
}

function setUpPhone() {
  const phoneButton = $("phone-button");
  phoneButton.replaceChildren(icon(Smartphone));
  phoneButton.addEventListener("click", () => openPhoneDialog().catch(toastError));
}

export { openPhoneDialog, setUpPhone };
