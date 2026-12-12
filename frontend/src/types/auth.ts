export interface RegisterRequest {
  email: string;
  password: string;
  fullName?: string;
  turnstileToken?: string | null;
}

export interface RegisterResponse {
  email: string;
  status: string;
  message: string;
}

export interface MessageResponse {
  message: string;
}

/** `GET /api/v1/auth/providers`. */
export interface ProvidersResponse {
  github: { enabled: boolean };
}

/** `POST /api/v1/auth/oauth/github/{authorize,link,reauth}`. */
export interface OAuthStartResponse {
  authorizationUrl: string;
}

/** `GET /api/v1/auth/me/sign-in-methods`; `github` is null while unlinked, `login` is null when GitHub gave none. */
export interface SignInMethodsResponse {
  hasPassword: boolean;
  github: { login: string | null; linkedAt: string } | null;
}

/** Intents that start from a signed-in session; sign-in itself needs none. */
export type GitHubSessionIntent = 'link' | 'reauth';

export interface WorkspaceInvitationSummary {
  id: string;
  workspaceId: string;
  email: string;
  role: 'OWNER' | 'ADMIN' | 'MEMBER';
  status: 'PENDING' | 'ACCEPTED' | 'REVOKED' | 'EXPIRED';
  invitedBy: string;
  expiresAt: string;
  createdAt: string;
}

export interface PersonalAccessTokenSummary {
  id: string;
  name: string;
  tokenPrefix: string;
  expiresAt: string | null;
  lastUsedAt: string | null;
  createdAt: string;
  expired: boolean;
}

export interface CreatedPersonalAccessTokenResponse {
  id: string;
  name: string;
  token: string;
  tokenPrefix: string;
  expiresAt: string | null;
  createdAt: string;
}
