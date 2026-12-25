import { stripLocationToFile } from './stripLocation';
import { extensionOf, isInWindow, mimeTypeOf, type Candidate, type CandidateResult, type TimeWindow } from './candidates';

// Browser preview only: a file chooser stands in for the phone's photo picker.
export const importMode: 'scan' | 'pick' = 'pick';

export function loadCandidates(window: TimeWindow): Promise<CandidateResult> {
  return new Promise((resolve) => {
    const input = document.createElement('input');
    input.type = 'file';
    input.accept = 'image/*';
    input.multiple = true;
    input.oncancel = () => resolve({ status: 'cancelled' });
    input.onchange = () => {
      const candidates = Array.from(input.files ?? []).map<Candidate>((file, index) => {
        const takenAt = new Date(file.lastModified).toISOString();
        const uri = URL.createObjectURL(file);
        return {
          key: `${index}-${file.name}`,
          previewUri: uri,
          sourceUri: uri,
          fileName: file.name,
          takenAt,
          inWindow: isInWindow(takenAt, window),
        };
      });
      resolve(candidates.length ? { status: 'ok', candidates } : { status: 'cancelled' });
    };
    input.click();
  });
}

export async function toUploadFile(candidate: Candidate): Promise<{ uri: string; mimeType: string }> {
  const uri = await stripLocationToFile(candidate.sourceUri as string, extensionOf(candidate.fileName));
  return { uri, mimeType: mimeTypeOf(candidate.fileName) };
}
