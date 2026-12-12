import { useEffect, useState } from 'react';
import { useLocation } from 'react-router-dom';
import { errorCodeMessage } from '../auth/authErrorMessage';
import { errorCodeFromSearch, removeQueryParams } from '../auth/oauthUrl';

/**
 * User-facing message for a `?error=<CODE>` redirect (GitHub sign-in or linking), or null. Read once on
 * arrival and then dropped from the address bar so a refresh does not repeat it.
 */
export function useUrlErrorMessage(): string | null {
  const location = useLocation();
  const [message] = useState(() => {
    const code = errorCodeFromSearch(location.search);
    return code ? errorCodeMessage(code) : null;
  });

  useEffect(() => {
    removeQueryParams('error');
  }, []);

  return message;
}
