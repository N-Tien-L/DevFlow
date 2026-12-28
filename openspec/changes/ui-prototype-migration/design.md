## Context

`docs/component-gallery/src/product` is the visual source. It uses Mantine, Radix, shadcn and fixtures. Production uses Tailwind 4 and its own small components.

## Decisions

1. **Port the look, keep the components.** Markup and classes change inside the existing pages. Requests, permissions and stored data do not. Exceptions, because the new shell needs them: the menu hook, the header context below, the sign-out guard and messages that follow the language (decisions 2, 7 and 8).
2. **One header.** The shell header is sticky and holds breadcrumbs, search, notifications, account menu, language and theme. A board adds only its archived and synchronization state to the header through `ShellSlotsContext`, so it has one bar instead of two. The account menu stays mounted in the shell and only receives the board's workspace and create actions, so a menu opened while the board loads keeps its focus. Without a shell, `BoardTopBar` still draws its own bar.
3. **Sidebar groups by available data.** Work, then workspace administration (role dependent) or board views. A board route does not name its workspace, so the board page hands its workspaces, boards and actions to the shell, which shows them as sidebar menus and in the breadcrumb. The backlog, report and automation pages load the same two lists for the menus only; if that fails, the page still works. Creating a board from the narrow-screen drawer closes the drawer first.
4. **Dark primary actions** use the light brand colour with dark text. A small rule in `index.css` applies this to the existing `bg-indigo-600 text-white` buttons until B2 and B3 replace them.
5. **Keep the DevFlow logo.** The prototype shows a placeholder icon. Changing the product logo needs its own decision.
6. **Onboarding stays inside the shell.** The prototype shows it without a sidebar. Production keeps search and notifications reachable there.
7. **Sign-out counts as leaving the page.** With unsaved workspace settings, the sign-out button asks first whatever modifier key is held. Links opened with a modifier do not ask, because the page stays.
8. **Public messages are built when shown.** Sign-in, registration, password, verification and MFA pages keep the reason of an error, not its text, so switching the language also translates an error already on the page (`useMessage`).
9. **Repository actions follow the API.** Test and disconnect are owner only on the server, so only owners see them. Rotating a secret now asks first, because it breaks the webhook until GitHub has the new secret.
10. **One notification store.** The new `/notifications` page and the bell share the store, the filters and the open-task action. Selecting an item does not mark it as read; opening its task or using the button does.
11. **Automation history is a fourth tab.** It used to sit below every tab.
12. **Account and workspace deletion** keep their feature flags. The split stack hides them until their routes open.
13. **Month calendar.** The month shows a count per day and lists the tasks of the chosen day beside it, instead of three chips per cell. A multi-day task counts on each of its days. Upcoming deadlines cover only the loaded period, and the panel says so. The week view keeps its chips and the list for the tasks that do not fit.
14. **Task list.** The list stays the default view with its preview. On wide screens a button hides the preview, because the full table does not fit beside it.

## Risks

- Token and radius changes also affect B2 and B3 screens before their own chunk. Screenshots and the full test suite cover the main ones.
- Bundle limits: JS at most +25 KiB or +10 % gzip per route, CSS at most +10 KiB or +10 % gzip, whichever is lower.
