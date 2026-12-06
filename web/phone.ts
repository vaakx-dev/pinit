import { Smartphone, X } from "lucide";
import type { PhoneConnection } from "../shared/types.ts";
import { api } from "./api.ts";
import { $, button, el, icon } from "./dom.ts";
import { toastError } from "./toast.ts";

async function openPhoneDialog() {
  const dialog = $<HTMLDialogElement>("phone-dialog");
  const close = button("Close", X, () => dialog.close());
  const { url, qr } = await api<PhoneConnection>("/api/connect");
  if (!url || !qr) {
    dialog.replaceChildren(
      el("h2", { textContent: "Tailscale isn't running" }),
      el("p", {
        textContent:
          "Install Tailscale from tailscale.com on this PC and your phone, sign in to the same account on both, then open this again.",
      }),
      close,
    );
  } else {
    const code = el("div", { className: "qr" });
    code.innerHTML = qr;
    dialog.replaceChildren(
      el("h2", { textContent: "Scan with your phone" }),
      code,
      el("p", { textContent: "Tailscale needs to be on on your phone. Or type this address:" }),
      el("p", { className: "address", textContent: url }),
      close,
    );
  }
  dialog.showModal();
}

export function setUpPhone() {
  const phoneButton = $("phone-button");
  phoneButton.prepend(icon(Smartphone));
  phoneButton.addEventListener("click", () => openPhoneDialog().catch(toastError));
}
