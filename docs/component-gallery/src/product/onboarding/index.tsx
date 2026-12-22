import type { WorkspaceRoute } from "../identity/contract";
import { Boards } from "./Boards";
import { Invitation } from "./Invitation";
import { CreateWorkspace, Workspaces } from "./Workspaces";

export default function Onboarding({ route }: { route: WorkspaceRoute }) {
  return (
    <div data-onboarding={route}>
      {route === "workspaces/new" ? <CreateWorkspace />
        : route === "boards" ? <Boards />
        : route === "invitations/accept" ? <Invitation />
        : <Workspaces />}
    </div>
  );
}
