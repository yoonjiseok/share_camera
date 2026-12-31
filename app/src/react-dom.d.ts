// The one function of react-dom this app calls itself (@types/react-dom is not installed).
declare module 'react-dom' {
  export function createPortal(children: import('react').ReactNode, container: Element): import('react').ReactElement;
}
