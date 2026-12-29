import { useContext, useEffect } from 'react';
import { UNSAFE_DataRouterContext as DataRouterContext, useBlocker, type Blocker, type BlockerFunction } from 'react-router-dom';

interface LeaveGuardProps {
  /** Whether going to this address would drop what was typed. */
  blocks: BlockerFunction;
  onBlocked(blocker: Extract<Blocker, { state: 'blocked' }>): void;
}

function ActiveGuard({ blocks, onBlocked }: LeaveGuardProps) {
  const blocker = useBlocker(blocks);
  useEffect(() => {
    if (blocker.state === 'blocked') onBlocked(blocker);
  }, [blocker, onBlocked]);
  return null;
}

/** Stops the Back and Forward buttons and links while there is unsaved work. A router without history blocking is left alone. */
export function LeaveGuard(props: LeaveGuardProps) {
  return useContext(DataRouterContext) ? <ActiveGuard {...props} /> : null;
}
