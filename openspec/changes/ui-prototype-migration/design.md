## Context

`docs/component-gallery/src/product` is the visual source. It uses Mantine, Radix, shadcn and fixtures. Production uses Tailwind 4 and its own small components.

## Decisions

1. **Port the look, keep the components.** Markup and classes change inside the existing pages. Hooks, requests and state transitions do not.
2. **One header.** The shell header is sticky and holds breadcrumbs, search, notifications, account menu, language and theme. The board view renders its workspace and board pickers and its own account menu into the header through `ShellSlotsContext`, so a board has one bar instead of two. Without a shell, `BoardTopBar` still draws its own bar.
3. **Sidebar groups by available data.** Work, then workspace administration (role dependent) or board views. The workspace switcher appears where the route names a workspace. Moving the board pickers into the sidebar needs board state in the shell and belongs to B3.
4. **Dark primary actions** use the light brand colour with dark text. A small rule in `index.css` applies this to the existing `bg-indigo-600 text-white` buttons until B2 and B3 replace them.
5. **Keep the DevFlow logo.** The prototype shows a placeholder icon. Changing the product logo needs its own decision.
6. **Onboarding stays inside the shell.** The prototype shows it without a sidebar. Production keeps search and notifications reachable there.

## Risks

- Token and radius changes also affect B2 and B3 screens before their own chunk. Screenshots and the full test suite cover the main ones.
- Bundle limits: JS at most +25 KiB or +10 % gzip per route, CSS at most +10 KiB or +10 % gzip, whichever is lower.
