import { ACCEPTED_TYPES } from './imageFormat';

// Opens the phone's own camera ('camera') or its photo library ('library') through a file
// input. Must be called directly from a tap: browsers refuse to open it otherwise.
export function pickFiles(source: 'camera' | 'library', onPicked: (files: File[]) => void): void {
  // One input at a time; a cancelled one may not report it in every browser.
  document.querySelectorAll('input[data-photo-input]').forEach((node) => node.remove());

  const input = document.createElement('input');
  input.type = 'file';
  input.setAttribute('data-photo-input', source);
  if (source === 'camera') {
    // "image/*" with capture is what reliably opens the camera itself.
    input.accept = 'image/*';
    input.setAttribute('capture', 'environment');
  } else {
    input.accept = ACCEPTED_TYPES;
    input.multiple = true;
  }
  // iOS Safari only reports the choice of an input that is in the page.
  input.style.display = 'none';
  input.oncancel = () => input.remove();
  input.onchange = () => {
    const files = Array.from(input.files ?? []);
    input.remove();
    if (files.length > 0) onPicked(files);
  };
  document.body.appendChild(input);
  input.click();
}
