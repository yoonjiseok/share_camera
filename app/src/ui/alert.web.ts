// Browser preview only: maps the Alert.alert calls the screens use onto window.alert / confirm.
type Button = { text?: string; style?: 'default' | 'cancel' | 'destructive'; onPress?: () => void };

export const Alert = {
  alert(title: string, message?: string, buttons?: Button[]) {
    const text = message ? `${title}\n\n${message}` : title;
    if (!buttons || buttons.length < 2) {
      window.alert(text);
      buttons?.[0]?.onPress?.();
      return;
    }
    const cancel = buttons.find((button) => button.style === 'cancel');
    const confirm = buttons.find((button) => button !== cancel);
    if (window.confirm(text)) confirm?.onPress?.();
    else cancel?.onPress?.();
  },
};
