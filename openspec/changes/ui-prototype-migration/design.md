## Context

`docs/component-gallery/src/product` is the visual source. It uses Mantine, Radix, shadcn and fixtures. Production uses Tailwind 4 and its own small components.

## Decisions

1. **Port the look, keep the components.** Markup and classes change inside the existing pages. Requests, permissions and stored data do not. Exceptions, because the new shell needs them: the menu hook, the header context below, the sign-out guard and messages that follow the language (decisions 2, 7 and 8).
2. **One header.** The shell header is sticky and holds breadcrumbs, search, notifications, account menu, language and theme. A board adds only its archived and synchronization state to the header through `ShellSlotsContext`, so it has one bar instead of two. The account menu stays mounted in the shell and only receives the board's workspace and create actions, so a menu opened while the board loads keeps its focus. Without a shell, `BoardTopBar` still draws its own bar.
3. **Sidebar menus by available data.** Decision 19 lists the groups. A board route does not name its workspace, so the board page hands its workspaces, boards and actions to the shell, which shows them as sidebar menus and in the breadcrumb. The backlog, report and automation pages load the same two lists for the menus only; if that fails, the page still works. Creating a board from the narrow-screen drawer closes the drawer first.
4. **Dark primary actions** use the light brand colour with dark text. A small rule in `index.css` applies this to the existing `bg-indigo-600 text-white` buttons until B2 and B3 replace them.
5. **Keep the DevFlow logo.** The prototype shows a placeholder icon. Changing the product logo needs its own decision.
6. **Onboarding stays inside the shell.** The prototype shows it without a sidebar. Production keeps search and notifications reachable there.
7. **Sign-out counts as leaving the page.** With unsaved workspace settings, the sign-out button asks first whatever modifier key is held. Links opened with a modifier do not ask, because the page stays.
8. **Public messages are built when shown.** Sign-in, registration, password, verification and MFA pages keep the reason of an error, not its text, so switching the language also translates an error already on the page (`useMessage`).
9. **Repository actions follow the API.** Test and disconnect are owner only on the server, so only owners see them. Rotating a secret now asks first, because it breaks the webhook until GitHub has the new secret.
10. **One notification store.** The new `/notifications` page and the bell share the store, the filters and the open-task action. Selecting an item does not mark it as read; opening its task or using the button does.
11. **Automation history is a fourth tab.** It used to sit below every tab.
12. **Account and workspace deletion** keep their feature flags. The split stack hides them until their routes open.
13. **Board screens follow the prototype, Kanban first (owner, 29 December 2026).** The owner compared the running app with the prototype and decided that the board must look and work like it. A board opens in Kanban. A link that names another view (`?view=list`, `timeline`, `calendar`) still opens that view. This replaces the earlier choices to open the list first and to keep the month calendar with a list beside it.
14. **Task cards show signals only when they say something.** Type, priority, points, checklist, pull request and CI are small marks in the rows of the prototype's card. Their full words are in the tooltip and the accessible name. The whole card is the drag handle, and a separate button moves it by keyboard.
15. **The task detail opens for reading.** Title, labels, properties and description are text with their own edit button. All other fields are in one configuration panel. The panel and the text share one draft, so version conflicts and the unsaved-changes guard work as before. The acceptance criteria are the task's checklist and stand under the description.
16. **Git and CI are grouped by repository.** A CI run names its repository and commit but no pull request. The runs therefore stand under the pull requests of their repository, not under one pull request.
17. **The task list has no preview.** The task detail shows what the preview showed and steps to the previous and next task of the list. The table shows every column. The chosen columns and the page size are kept in the browser. A selection holds task IDs, so it survives paging. A bulk action is confirmed in a dialog that names the tasks.
18. **The timeline and the calendar plan tasks without a due date.** The loaded board already has these tasks, so no new endpoint is needed. The calendar counts the tasks due on each day, and its upcoming deadlines look 92 days ahead through the existing schedule endpoint.
19. **Sidebar entries for what exists.** The groups are work, planning and operations. The prototype's overview dashboard and AI triage page have no backend and get no entry. Backlog and sprint are one page and one entry. Without an open board the sidebar lists the workspace pages.
20. **`/boards` returns to the last workspace** when the address names none, so the board entries on other pages do not lead to a different workspace.
21. **The board decides where a card lands, not the drag library (owner, 29 December 2026).** The library lifts the card, scrolls at the edges and handles the sensors. `useCardDrag` compares the middle of the card with the layout of the other cards and names one place. The block, the outline and the saved position all use that place. Board data does not change before the drop. A save or a sync that goes well shows only in the header, because a bar above the board would push the columns down at every drop.

## Risks

- Token and radius changes also affect B2 and B3 screens before their own chunk. Screenshots and the full test suite cover the main ones.
- Bundle limits: JS at most +25 KiB or +10 % gzip per route, CSS at most +10 KiB or +10 % gzip, whichever is lower.
