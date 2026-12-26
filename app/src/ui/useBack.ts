import { type Href, useRouter } from 'expo-router';

// The back arrow. After a reload (or a link opened directly) there is no history to go back
// to: open the screen's logical parent instead.
export function useBack(parent: Href): () => void {
  const router = useRouter();
  return () => (router.canGoBack() ? router.back() : router.replace(parent));
}
