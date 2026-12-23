import { createContext, useContext, type Dispatch, type SetStateAction } from "react";

import type { Access, WorkspaceAction } from "../workspace/model";

export const authRoutes = ["login", "register", "oauth/github/callback", "verify-email",
  "forgot-password", "reset-password", "mfa"] as const;
export const workspaceRoutes = ["workspaces", "workspaces/new", "invitations/accept", "boards"] as const;
export type AuthRoute = typeof authRoutes[number];
export type WorkspaceRoute = typeof workspaceRoutes[number];
export type Destination = AuthRoute | WorkspaceRoute | "account" | "dashboard" | "settings" | "first-board";
export type Session = "guest" | "pending" | "authenticated" | "expired";
export type BoardTask = { id?: string; title: string; description?: string; column: number };
export type BoardFixture = { id: string; name: string; description?: string; archived?: boolean; columns: string[]; tasks?: BoardTask[]; warning?: string; sample?: "core" | "mobile" | "studio" };
export type WorkspaceFixture = { id: string; name: string; boards: BoardFixture[]; access?: Access };
export type Identity = {
  session: Session;
  user: "demo" | "new";
  go: (route: Destination, replace?: boolean) => void;
  startRegistration: () => void;
  signIn: () => void;
  completeRegistration: () => void;
  scheduleRefresh: (renew: boolean) => void;
  accountData: Record<string, unknown>;
  setAccountData: Dispatch<SetStateAction<Record<string, unknown>>>;
  signOut: (expired?: boolean) => void;
  reset: () => void;
  mfa: boolean;
  setMfa: (enabled: boolean) => void;
  codes: string[];
  setCodes: Dispatch<SetStateAction<string[]>>;
  workspaces: WorkspaceFixture[];
  setWorkspaces: Dispatch<SetStateAction<WorkspaceFixture[]>>;
  applyWorkspace: (id: string, action: WorkspaceAction) => void;
  getWorkspace: (id: string) => WorkspaceFixture | undefined;
  selectedId: string;
  selectWorkspace: (id: string) => void;
  openBoard: (workspace: WorkspaceFixture, board: BoardFixture) => void;
  loginForInvite: () => void;
};
export const IdentityContext = createContext<Identity | null>(null);
export function useIdentity() {
  const value = useContext(IdentityContext);
  if (!value) throw new Error("Missing identity provider");
  return value;
}

// Only non-sensitive account metadata belongs here, never form fields or one-time displays.
export function useAccountValue<T>(key: string, initial: T): [T, Dispatch<SetStateAction<T>>] {
  const { accountData, setAccountData } = useIdentity();
  const read = (data: Record<string, unknown>) => Object.hasOwn(data, key) ? data[key] as T : initial;
  return [read(accountData), value => setAccountData(data => ({
    ...data, [key]: typeof value === "function" ? (value as (v: T) => T)(read(data)) : value,
  }))];
}
