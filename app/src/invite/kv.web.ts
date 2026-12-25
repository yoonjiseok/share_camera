// Browser preview only: expo-secure-store has no web support.
export const getItem = async (key: string) => window.sessionStorage.getItem(key);
export const setItem = async (key: string, value: string) => window.sessionStorage.setItem(key, value);
export const deleteItem = async (key: string) => window.sessionStorage.removeItem(key);
