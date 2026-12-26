// Messages and confirmations. A plain notice uses the browser's own alert; anything with a
// choice is shown in the site's sheet (ConfirmHost).
export type AlertButton = { text?: string; style?: 'default' | 'cancel' | 'destructive'; onPress?: () => void };
export type Confirmation = { title: string; message?: string; buttons: AlertButton[] };

let waiting: Confirmation[] = [];
const listeners = new Set<() => void>();
const publish = (next: Confirmation[]) => {
  waiting = next;
  listeners.forEach((listener) => listener());
};

export const confirmations = {
  subscribe(listener: () => void): () => void {
    listeners.add(listener);
    return () => listeners.delete(listener);
  },
  current: (): Confirmation | null => waiting[0] ?? null,
  // Answers the one on screen: with a button, or with its cancel button when dismissed.
  answer(button?: AlertButton): void {
    const [first, ...rest] = waiting;
    if (!first) return;
    publish(rest);
    (button ?? first.buttons.find((other) => other.style === 'cancel'))?.onPress?.();
  },
};

export const Alert = {
  alert(title: string, message?: string, buttons?: AlertButton[]) {
    if (!buttons || buttons.length < 2) {
      window.alert(message ? `${title}\n\n${message}` : title);
      buttons?.[0]?.onPress?.();
      return;
    }
    publish([...waiting, { title, message, buttons }]);
  },
};
