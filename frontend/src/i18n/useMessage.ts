import { useCallback, useState } from 'react';

/** Text built when it is shown, so a message already on screen follows a language change. */
export type Message = () => string;

/** State for one message. Build it with `translate`, not with the `t` of the render that caused it. */
export function useMessage(initial?: Message | null): [string | null, (next: Message | null) => void] {
  // Wrapped, because React would call a bare function as a state initializer or updater.
  const [state, setState] = useState(() => (initial ? { text: initial } : null));
  const setMessage = useCallback((next: Message | null) => setState(next && { text: next }), []);
  return [state?.text() ?? null, setMessage];
}
