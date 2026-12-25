import * as SecureStore from 'expo-secure-store';

// Small key-value store in the device keychain / keystore. The browser preview uses kv.web.ts.
export const getItem = (key: string) => SecureStore.getItemAsync(key);
export const setItem = (key: string, value: string) => SecureStore.setItemAsync(key, value);
export const deleteItem = (key: string) => SecureStore.deleteItemAsync(key);
