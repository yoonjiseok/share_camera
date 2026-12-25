import {
  AuthorizationStatus,
  getInitialNotification,
  getMessaging,
  getToken,
  onMessage,
  onNotificationOpenedApp,
  onTokenRefresh,
  requestPermission,
} from '@react-native-firebase/messaging';
import { PermissionsAndroid, Platform } from 'react-native';

import { api } from '../api';

// Push notifications through Firebase Cloud Messaging. The browser preview uses push.web.ts.
// Every call is guarded: without the Firebase config files the native side is not
// initialised and these functions quietly do nothing.
// The push token is never logged.

// Where a notification leads. The server puts these in the message's data payload.
export type PushTarget = { roomId?: string; gatheringId?: string };

type Handlers = {
  // The user tapped a notification.
  onOpen: (target: PushTarget) => void;
  // A notification arrived while the app was open: reload what is on screen.
  onForeground: () => void;
};

let registeredToken: string | null = null;

function toTarget(data: Record<string, unknown> | undefined): PushTarget {
  const text = (value: unknown) => (typeof value === 'string' && value ? value : undefined);
  return { roomId: text(data?.roomId), gatheringId: text(data?.gatheringId) };
}

async function allowed(): Promise<boolean> {
  if (Platform.OS === 'android') {
    if (Number(Platform.Version) < 33) return true;
    const result = await PermissionsAndroid.request(PermissionsAndroid.PERMISSIONS.POST_NOTIFICATIONS);
    return result === PermissionsAndroid.RESULTS.GRANTED;
  }
  const status = await requestPermission(getMessaging());
  return status === AuthorizationStatus.AUTHORIZED || status === AuthorizationStatus.PROVISIONAL;
}

// Asks for permission and registers this device's token with the server.
export async function registerPush(): Promise<void> {
  try {
    if (!(await allowed())) return;
    const token = await getToken(getMessaging());
    await api.registerDevice(Platform.OS === 'ios' ? 'ios' : 'android', token);
    registeredToken = token;
  } catch {
    // Firebase is not configured, or the device is offline. Tried again on next launch.
  }
}

// Call before the session is cleared, while the server still accepts the access token.
export async function unregisterPush(): Promise<void> {
  try {
    const token = registeredToken ?? (await getToken(getMessaging()));
    registeredToken = null;
    await api.unregisterDevice(token);
  } catch {
    // Nothing registered, or offline: the server drops stale tokens when sending fails.
  }
}

export function subscribePush({ onOpen, onForeground }: Handlers): () => void {
  try {
    const messaging = getMessaging();
    const unsubscribe = [
      onMessage(messaging, () => onForeground()),
      onNotificationOpenedApp(messaging, (message) => onOpen(toTarget(message.data))),
      onTokenRefresh(messaging, (token) => {
        registeredToken = token;
        void api.registerDevice(Platform.OS === 'ios' ? 'ios' : 'android', token).catch(() => {});
      }),
    ];
    // The app was launched by tapping a notification.
    void getInitialNotification(messaging)
      .then((message) => message && onOpen(toTarget(message.data)))
      .catch(() => {});
    return () => unsubscribe.forEach((stop) => stop());
  } catch {
    return () => {};
  }
}
