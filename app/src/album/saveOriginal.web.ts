// Browser preview only: "save to phone" becomes a browser download.
export async function saveOriginal(url: string, fileName: string): Promise<void> {
  const blob = await (await fetch(url)).blob();
  const href = URL.createObjectURL(blob);
  const link = document.createElement('a');
  link.href = href;
  link.download = fileName;
  document.body.appendChild(link);
  link.click();
  link.remove();
  setTimeout(() => URL.revokeObjectURL(href), 10_000);
}

export async function ensureSavePermission(): Promise<boolean> {
  return true;
}

export async function saveLocalFileToLibrary(_uri: string): Promise<void> {}
