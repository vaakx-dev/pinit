import { CheckCheck, X, type IconNode } from "lucide";
import type { Pin } from "../shared/types.ts";
import { $, button, el } from "./dom.ts";
import { toastError } from "./toast.ts";

export interface SelectionAction {
  label: string;
  icon: IconNode;
  run: (pins: Pin[]) => Promise<void>;
  danger?: boolean;
}

const selected = new Map<string, Pin>();
const cardPins = new WeakMap<HTMLElement, Pin>();
let actions: SelectionAction[] = [];

export const isSelecting = () => document.body.classList.contains("selecting");
export const selectedPins = () => [...selected.values()];
export const canSelect = () => actions.length > 0;
export const selectionActions = () => actions;

const viewCards = () => document.querySelectorAll<HTMLElement>("#view .card");

function selectAll() {
  for (const card of viewCards()) {
    const pin = cardPins.get(card);
    if (pin) selected.set(pin.id, pin);
  }
  render();
}

async function runAction(action: SelectionAction) {
  const pins = selectedPins();
  stopSelecting();
  try {
    await action.run(pins);
  } catch (error) {
    toastError(error);
  }
}

function actionButton(action: SelectionAction) {
  const className = action.danger ? "button danger" : "button";
  const node = button(action.label, action.icon, () => runAction(action), { className });
  node.disabled = selected.size === 0;
  return node;
}

function render() {
  for (const card of viewCards()) card.classList.toggle("selected", selected.has(card.dataset.pinId ?? ""));
  const bar = $("selection-bar");
  bar.hidden = !isSelecting();
  if (bar.hidden) return;
  bar.replaceChildren(
    button("Stop selecting", X, stopSelecting, { className: "icon-button", iconOnly: true }),
    el("span", { className: "selection-count", textContent: `${selected.size} selected` }),
    button("Select all", CheckCheck, selectAll),
    ...actions.map(actionButton),
  );
}

export function registerCard(card: HTMLElement, pin: Pin) {
  cardPins.set(card, pin);
}

export function startSelecting(pin?: Pin) {
  document.body.classList.add("selecting");
  if (pin) selected.set(pin.id, pin);
  render();
}

export function stopSelecting() {
  selected.clear();
  document.body.classList.remove("selecting");
  render();
}

export function togglePin(pin: Pin) {
  if (selected.has(pin.id)) selected.delete(pin.id);
  else selected.set(pin.id, pin);
  render();
}

export function setSelectionActions(list: SelectionAction[]) {
  actions = list;
  stopSelecting();
}
