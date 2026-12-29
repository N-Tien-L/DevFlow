## Context

`docs/component-gallery/src/product` is the visual source. It uses Mantine, Radix, shadcn and fixtures. Production uses Tailwind 4 and its own small components.

## Decisions

1. **Port the look, keep the components.** Markup and classes change inside the existing pages. Requests, permissions and stored data do not. Exceptions, because the new shell needs them: the menu hook, the header context below, the sign-out guard and messages that follow the language (decisions 2, 7 and 8).
2. **One header.** The shell header is sticky and holds breadcrumbs, search, notifications, account menu, language and theme. The board view renders its workspace and board pickers into the header through `ShellSlotsContext`, so a board has one bar instead of two. The account menu stays mounted in the shell and only receives the board's workspace and create actions, so a menu opened while the board loads keeps its focus. From 640 to 1023 px the pickers have their own row. Without a shell, `BoardTopBar` still draws its own bar.
3. **Sidebar groups by available data.** Work, then workspace administration (role dependent) or board views. The workspace switcher appears where the route names a workspace. Moving the board pickers into the sidebar needs board state in the shell and belongs to B3.
4. **Dark primary actions** use the light brand colour with dark text. A small rule in `index.css` applies this to the existing `bg-indigo-600 text-white` buttons until B2 and B3 replace them.
5. **Keep the DevFlow logo.** The prototype shows a placeholder icon. Changing the product logo needs its own decision.
6. **Onboarding stays inside the shell.** The prototype shows it without a sidebar. Production keeps search and notifications reachable there.
7. **Sign-out counts as leaving the page.** With unsaved workspace settings, the sign-out button asks first whatever modifier key is held. Links opened with a modifier do not ask, because the page stays.
8. **Public messages are built when shown.** Sign-in, registration, password, verification and MFA pages keep the reason of an error, not its text, so switching the language also translates an error already on the page (`useMessage`).
9. **Repository actions follow the API.** Test and disconnect are owner only on the server, so only owners see them. Rotating a secret now asks first, because it breaks the webhook until GitHub has the new secret.
10. **One notification store.** The new `/notifications` page and the bell share the store, the filters and the open-task action. Selecting an item does not mark it as read; opening its task or using the button does.
11. **Automation history is a fourth tab.** It used to sit below every tab.
12. **Account and workspace deletion** keep their feature flags. The split stack hides them until their routes open.

## Risks

- Token and radius changes also affect B2 and B3 screens before their own chunk. Screenshots and the full test suite cover the main ones.
- Bundle limits: JS at most +25 KiB or +10 % gzip per route, CSS at most +10 KiB or +10 % gzip, whichever is lower.
