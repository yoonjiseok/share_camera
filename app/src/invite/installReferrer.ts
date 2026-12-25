import AsyncStorage from '@react-native-async-storage/async-storage';
import * as Application from 'expo-application';
import { Platform } from 'react-native';

import { inviteCodeFromReferrer, savePendingInviteIfNone } from './pendingInvite';

// Android only. Someone without the app opens an invite link, is sent to the Play Store with
// `referrer=invite_code=<code>`, and installs. On the first launch the Play Install Referrer
// hands that string back, and the invite continues like one opened before login.
// iOS has no such mechanism and nothing is built for it; the browser preview uses the .web file.

const CHECKED_KEY = 'sharecamera.installReferrerChecked';

let running: Promise<void> | null = null;

// Reads the referrer once per install. Safe to call on every launch.
export function captureInstallInvite(): Promise<void> {
  running ??= capture();
  return running;
}

async function capture(): Promise<void> {
  if (Platform.OS !== 'android') return;
  try {
    if (await AsyncStorage.getItem(CHECKED_KEY)) return;
    const code = inviteCodeFromReferrer(await Application.getInstallReferrerAsync());
    if (code) await savePendingInviteIfNone(code);
    await AsyncStorage.setItem(CHECKED_KEY, '1');
  } catch {
    // Not installed from Google Play, or Play services unavailable: tried again next launch.
  }
}
