# Nhật ký đã lọc · Chromium / Playwright Core 1.66.0 / Node 26.14.0

Build npm run build (tsc -b && vite build) thành công. ✓ built in 4.68s

## Mã thoát từng script

| tests/*.mjs | Lượt 1 | Chạy lại |
|---|---|---|
| accessibility | 0 | — |
| ai-actions | 0 | — |
| board | 0 | — |
| calendar-spacing | 0 | — |
| card-open | 0 | — |
| choices | 0 | — |
| ci-history | 0 | — |
| cold-load | 0 | — |
| compare | 0 | — |
| contrast | 0 | — |
| dashboard-actions | 0 | — |
| dashboard-matrix | 0 | — |
| dashboard-touch | 0 | — |
| density | 0 | — |
| drag-anchor | 0 | — |
| flow | 0 | — |
| forms | 0 | — |
| inbox-actions | 0 | — |
| inbox-matrix | 0 | — |
| journey | 0 | — |
| kibo | 0 | — |
| loading | 0 | — |
| mobile | 0 | — |
| owner-layout | 0 | — |
| ownership | 0 | — |
| product-journeys | 1 | 0 |
| product-matrix | 0 | — |
| product-review | 0 | — |
| prototype-access | 0 | — |
| prototype-load | 1 | 0 |
| prototype-navigation | 0 | — |
| refinements | 0 | — |
| review | 0 | — |
| review-axe | 1 | 1 |
| screens | 0 | — |
| settings-actions | 0 | — |
| settings-matrix | 0 | — |
| sprint-view | 0 | — |
| table | 1 | 1 |
| team-review | 0 | — |
| triage-matrix | 1 | 1 |

## Product journeys

### 6/7

| Journey | Kết quả | Bước đã chạy |
|---|---|---|
| morning | True | ✓ Dashboard bell to CI #882 with read badge and STOMP evidence · ✓ Claim failure, request help and hand off to another actor · ✓ AI analysis, timeout, retry, diff, and exactly one accepted item · ✓ Open checklist notice, verify task and preserve inbox context · ✓ CI fails then passes with matching history, inbox, dashboard and badges |
| planning | True | ✓ Create an unrelated card and move it using a pointer drag · ✓ Open from card body, set deadline and find the same card in filtered backlog · ✓ Find the task in Planning, edit its date and restore calendar day and scroll · ✓ Backlog retains the filter across detail and Planning navigation |
| keyboard-search-settings | False | ✓ Keyboard command search, focus trap, input shortcut and IME guard · ✓ Switch board and workspace without leaking tasks, notices or filters · × Persist notification preferences, suppress and receive a mention, restrict member mutations |
| keyboard-reduced-motion | True | ✓ Reduced motion, keyboard move, Escape cancellation and focus |
| touch | True | ✓ Touch opens drawer, Escape returns focus, and touch opens task · ✓ Touch hold and drag the card without opening its detail |
| recovery | True | ✓ Inbox stays readable offline and retries sync on an archived link · ✓ CI delivery failure retries and session reset restores seed |
| deep-links | True | ✓ Pasted task deep link closes in place, reload restores seed, unknown link falls back |

### 7/7

| Journey | Kết quả | Bước đã chạy |
|---|---|---|
| morning | True | ✓ Dashboard bell to CI #882 with read badge and STOMP evidence · ✓ Claim failure, request help and hand off to another actor · ✓ AI analysis, timeout, retry, diff, and exactly one accepted item · ✓ Open checklist notice, verify task and preserve inbox context · ✓ CI fails then passes with matching history, inbox, dashboard and badges |
| planning | True | ✓ Create an unrelated card and move it using a pointer drag · ✓ Open from card body, set deadline and find the same card in filtered backlog · ✓ Find the task in Planning, edit its date and restore calendar day and scroll · ✓ Backlog retains the filter across detail and Planning navigation |
| keyboard-search-settings | True | ✓ Keyboard command search, focus trap, input shortcut and IME guard · ✓ Switch board and workspace without leaking tasks, notices or filters · ✓ Persist notification preferences, suppress and receive a mention, restrict member mutations |
| keyboard-reduced-motion | True | ✓ Reduced motion, keyboard move, Escape cancellation and focus |
| touch | True | ✓ Touch opens drawer, Escape returns focus, and touch opens task · ✓ Touch hold and drag the card without opening its detail |
| recovery | True | ✓ Inbox stays readable offline and retries sync on an archived link · ✓ CI delivery failure retries and session reset restores seed |
| deep-links | True | ✓ Pasted task deep link closes in place, reload restores seed, unknown link falls back |

## Kiểm tra bổ sung

```text
member repos rows 0 hasRepoName true hasChannel false
member channels rows 2 hasRepoName true hasChannel true
member members rows 4 hasRepoName false hasChannel false
small buttons []
maxLength 100
long accepted 1 false
long detail width [ 960, 960 ]
after back #product/board
login => #product/dashboard
account => #product/dashboard
workspaces => #product/dashboard
reports => #product/dashboard
automation => #product/dashboard
my-tasks => #product/dashboard
board/task/T-999999 => #product/board
status filter pressed true
hidden activity 0
sort [ 'ascending' ]
small roles [
  [ 16, 16, 'checkbox' ],
  [ 16, 16, 'checkbox' ],
  [ 16, 16, 'checkbox' ],
  [ 16, 16, 'checkbox' ],
  [ 16, 16, 'checkbox' ],
  [ 16, 16, 'checkbox' ]
]
menu 5
columns before/after 8 7
sprint loaded
```

## Product matrix

{'attempted': 160, 'inspected': 160, 'screenshots': 10, 'routeOrCaptureErrors': 0, 'overflowing': 0, 'appearanceMismatch': 0, 'axeViolations': 0, 'axeManualReview': 52, 'browserIssues': 0, 'consoleWarnings': 0}

| Tổ hợp | Route | Tràn px | Vi phạm axe | Phải xem tay |
|---|---|---|---|---|
| dashboard-1440-vi-light | dashboard | 0 | 0 | — |
| board-1440-vi-light | board | 0 | 0 | — |
| detail-1440-vi-light | dashboard/task/T-201 | 0 | 0 | aria-hidden-focus |
| backlog-1440-vi-light | backlog | 0 | 0 | — |
| calendar-1440-vi-light | calendar | 0 | 0 | — |
| sprint-1440-vi-light | sprint | 0 | 0 | color-contrast |
| triage-1440-vi-light | triage | 0 | 0 | color-contrast |
| triage-142-1440-vi-light | triage/142 | 0 | 0 | — |
| notifications-1440-vi-light | notifications | 0 | 0 | — |
| settings-1440-vi-light | settings | 0 | 0 | — |
| dashboard-1440-vi-dark | dashboard | 0 | 0 | — |
| board-1440-vi-dark | board | 0 | 0 | — |
| detail-1440-vi-dark | dashboard/task/T-201 | 0 | 0 | aria-hidden-focus |
| backlog-1440-vi-dark | backlog | 0 | 0 | — |
| calendar-1440-vi-dark | calendar | 0 | 0 | — |
| sprint-1440-vi-dark | sprint | 0 | 0 | color-contrast |
| triage-1440-vi-dark | triage | 0 | 0 | color-contrast |
| triage-142-1440-vi-dark | triage/142 | 0 | 0 | — |
| notifications-1440-vi-dark | notifications | 0 | 0 | — |
| settings-1440-vi-dark | settings | 0 | 0 | — |
| dashboard-1440-en-light | dashboard | 0 | 0 | — |
| board-1440-en-light | board | 0 | 0 | — |
| detail-1440-en-light | dashboard/task/T-201 | 0 | 0 | aria-hidden-focus |
| backlog-1440-en-light | backlog | 0 | 0 | — |
| calendar-1440-en-light | calendar | 0 | 0 | — |
| sprint-1440-en-light | sprint | 0 | 0 | color-contrast |
| triage-1440-en-light | triage | 0 | 0 | color-contrast |
| triage-142-1440-en-light | triage/142 | 0 | 0 | — |
| notifications-1440-en-light | notifications | 0 | 0 | — |
| settings-1440-en-light | settings | 0 | 0 | — |
| dashboard-1440-en-dark | dashboard | 0 | 0 | — |
| board-1440-en-dark | board | 0 | 0 | — |
| detail-1440-en-dark | dashboard/task/T-201 | 0 | 0 | aria-hidden-focus |
| backlog-1440-en-dark | backlog | 0 | 0 | — |
| calendar-1440-en-dark | calendar | 0 | 0 | — |
| sprint-1440-en-dark | sprint | 0 | 0 | color-contrast |
| triage-1440-en-dark | triage | 0 | 0 | color-contrast |
| triage-142-1440-en-dark | triage/142 | 0 | 0 | — |
| notifications-1440-en-dark | notifications | 0 | 0 | — |
| settings-1440-en-dark | settings | 0 | 0 | — |
| dashboard-1280-vi-light | dashboard | 0 | 0 | — |
| board-1280-vi-light | board | 0 | 0 | — |
| detail-1280-vi-light | dashboard/task/T-201 | 0 | 0 | aria-hidden-focus |
| backlog-1280-vi-light | backlog | 0 | 0 | — |
| calendar-1280-vi-light | calendar | 0 | 0 | color-contrast |
| sprint-1280-vi-light | sprint | 0 | 0 | — |
| triage-1280-vi-light | triage | 0 | 0 | color-contrast |
| triage-142-1280-vi-light | triage/142 | 0 | 0 | — |
| notifications-1280-vi-light | notifications | 0 | 0 | — |
| settings-1280-vi-light | settings | 0 | 0 | — |
| dashboard-1280-vi-dark | dashboard | 0 | 0 | — |
| board-1280-vi-dark | board | 0 | 0 | — |
| detail-1280-vi-dark | dashboard/task/T-201 | 0 | 0 | aria-hidden-focus |
| backlog-1280-vi-dark | backlog | 0 | 0 | — |
| calendar-1280-vi-dark | calendar | 0 | 0 | color-contrast |
| sprint-1280-vi-dark | sprint | 0 | 0 | — |
| triage-1280-vi-dark | triage | 0 | 0 | color-contrast |
| triage-142-1280-vi-dark | triage/142 | 0 | 0 | — |
| notifications-1280-vi-dark | notifications | 0 | 0 | — |
| settings-1280-vi-dark | settings | 0 | 0 | — |
| dashboard-1280-en-light | dashboard | 0 | 0 | — |
| board-1280-en-light | board | 0 | 0 | — |
| detail-1280-en-light | dashboard/task/T-201 | 0 | 0 | aria-hidden-focus |
| backlog-1280-en-light | backlog | 0 | 0 | — |
| calendar-1280-en-light | calendar | 0 | 0 | color-contrast |
| sprint-1280-en-light | sprint | 0 | 0 | — |
| triage-1280-en-light | triage | 0 | 0 | color-contrast |
| triage-142-1280-en-light | triage/142 | 0 | 0 | — |
| notifications-1280-en-light | notifications | 0 | 0 | — |
| settings-1280-en-light | settings | 0 | 0 | — |
| dashboard-1280-en-dark | dashboard | 0 | 0 | — |
| board-1280-en-dark | board | 0 | 0 | — |
| detail-1280-en-dark | dashboard/task/T-201 | 0 | 0 | aria-hidden-focus |
| backlog-1280-en-dark | backlog | 0 | 0 | — |
| calendar-1280-en-dark | calendar | 0 | 0 | color-contrast |
| sprint-1280-en-dark | sprint | 0 | 0 | — |
| triage-1280-en-dark | triage | 0 | 0 | color-contrast |
| triage-142-1280-en-dark | triage/142 | 0 | 0 | — |
| notifications-1280-en-dark | notifications | 0 | 0 | — |
| settings-1280-en-dark | settings | 0 | 0 | — |
| dashboard-768-vi-light | dashboard | 0 | 0 | — |
| board-768-vi-light | board | 0 | 0 | color-contrast |
| detail-768-vi-light | dashboard/task/T-201 | 0 | 0 | aria-hidden-focus |
| backlog-768-vi-light | backlog | 0 | 0 | — |
| calendar-768-vi-light | calendar | 0 | 0 | — |
| sprint-768-vi-light | sprint | 0 | 0 | — |
| triage-768-vi-light | triage | 0 | 0 | color-contrast |
| triage-142-768-vi-light | triage/142 | 0 | 0 | — |
| notifications-768-vi-light | notifications | 0 | 0 | — |
| settings-768-vi-light | settings | 0 | 0 | — |
| dashboard-768-vi-dark | dashboard | 0 | 0 | — |
| board-768-vi-dark | board | 0 | 0 | color-contrast |
| detail-768-vi-dark | dashboard/task/T-201 | 0 | 0 | aria-hidden-focus |
| backlog-768-vi-dark | backlog | 0 | 0 | — |
| calendar-768-vi-dark | calendar | 0 | 0 | — |
| sprint-768-vi-dark | sprint | 0 | 0 | — |
| triage-768-vi-dark | triage | 0 | 0 | color-contrast |
| triage-142-768-vi-dark | triage/142 | 0 | 0 | — |
| notifications-768-vi-dark | notifications | 0 | 0 | — |
| settings-768-vi-dark | settings | 0 | 0 | — |
| dashboard-768-en-light | dashboard | 0 | 0 | — |
| board-768-en-light | board | 0 | 0 | color-contrast |
| detail-768-en-light | dashboard/task/T-201 | 0 | 0 | aria-hidden-focus |
| backlog-768-en-light | backlog | 0 | 0 | — |
| calendar-768-en-light | calendar | 0 | 0 | — |
| sprint-768-en-light | sprint | 0 | 0 | — |
| triage-768-en-light | triage | 0 | 0 | color-contrast |
| triage-142-768-en-light | triage/142 | 0 | 0 | — |
| notifications-768-en-light | notifications | 0 | 0 | — |
| settings-768-en-light | settings | 0 | 0 | — |
| dashboard-768-en-dark | dashboard | 0 | 0 | — |
| board-768-en-dark | board | 0 | 0 | color-contrast |
| detail-768-en-dark | dashboard/task/T-201 | 0 | 0 | aria-hidden-focus |
| backlog-768-en-dark | backlog | 0 | 0 | — |
| calendar-768-en-dark | calendar | 0 | 0 | — |
| sprint-768-en-dark | sprint | 0 | 0 | — |
| triage-768-en-dark | triage | 0 | 0 | color-contrast |
| triage-142-768-en-dark | triage/142 | 0 | 0 | — |
| notifications-768-en-dark | notifications | 0 | 0 | — |
| settings-768-en-dark | settings | 0 | 0 | — |
| dashboard-390-vi-light | dashboard | 0 | 0 | — |
| board-390-vi-light | board | 0 | 0 | color-contrast |
| detail-390-vi-light | dashboard/task/T-201 | 0 | 0 | aria-hidden-focus |
| backlog-390-vi-light | backlog | 0 | 0 | — |
| calendar-390-vi-light | calendar | 0 | 0 | color-contrast |
| sprint-390-vi-light | sprint | 0 | 0 | — |
| triage-390-vi-light | triage | 0 | 0 | color-contrast |
| triage-142-390-vi-light | triage/142 | 0 | 0 | — |
| notifications-390-vi-light | notifications | 0 | 0 | — |
| settings-390-vi-light | settings | 0 | 0 | — |
| dashboard-390-vi-dark | dashboard | 0 | 0 | — |
| board-390-vi-dark | board | 0 | 0 | color-contrast |
| detail-390-vi-dark | dashboard/task/T-201 | 0 | 0 | aria-hidden-focus |
| backlog-390-vi-dark | backlog | 0 | 0 | — |
| calendar-390-vi-dark | calendar | 0 | 0 | color-contrast |
| sprint-390-vi-dark | sprint | 0 | 0 | — |
| triage-390-vi-dark | triage | 0 | 0 | color-contrast |
| triage-142-390-vi-dark | triage/142 | 0 | 0 | — |
| notifications-390-vi-dark | notifications | 0 | 0 | — |
| settings-390-vi-dark | settings | 0 | 0 | — |
| dashboard-390-en-light | dashboard | 0 | 0 | — |
| board-390-en-light | board | 0 | 0 | color-contrast |
| detail-390-en-light | dashboard/task/T-201 | 0 | 0 | aria-hidden-focus |
| backlog-390-en-light | backlog | 0 | 0 | — |
| calendar-390-en-light | calendar | 0 | 0 | color-contrast |
| sprint-390-en-light | sprint | 0 | 0 | — |
| triage-390-en-light | triage | 0 | 0 | color-contrast |
| triage-142-390-en-light | triage/142 | 0 | 0 | — |
| notifications-390-en-light | notifications | 0 | 0 | — |
| settings-390-en-light | settings | 0 | 0 | — |
| dashboard-390-en-dark | dashboard | 0 | 0 | — |
| board-390-en-dark | board | 0 | 0 | color-contrast |
| detail-390-en-dark | dashboard/task/T-201 | 0 | 0 | aria-hidden-focus |
| backlog-390-en-dark | backlog | 0 | 0 | — |
| calendar-390-en-dark | calendar | 0 | 0 | color-contrast |
| sprint-390-en-dark | sprint | 0 | 0 | — |
| triage-390-en-dark | triage | 0 | 0 | color-contrast |
| triage-142-390-en-dark | triage/142 | 0 | 0 | — |
| notifications-390-en-dark | notifications | 0 | 0 | — |
| settings-390-en-dark | settings | 0 | 0 | — |


Đo lại locale và class dark trước/sau reload.

```text
initial [ 'en', true, undefined ]
reload [ 'vi', true, undefined ]
```

## Bổ sung · phím nối tiếp, reply, settings và axe 360

```text
search focused true
2 #product/backlog 0
3 #product/backlog 0
4 #product/backlog 0
1 #product/backlog 0
? #product/backlog 0
native tooltip attr true
done keys
comment max 1500
done reply
failed settings TimeoutError
axe360 dashboard [ [], [] ]
done dashboard
axe360 board [ [], [ 'color-contrast' ] ]
done board
axe360 backlog [ [], [] ]
done backlog
axe360 calendar [ [], [ 'color-contrast' ] ]
done calendar
axe360 sprint [ [], [] ]
done sprint
axe360 triage [ [], [ 'color-contrast' ] ]
done triage
axe360 triage/142 [ [], [] ]
done triage/142
axe360 notifications [ [], [] ]
done notifications
axe360 settings [ [], [] ]
done settings
axe360 board/task/T-201 [ [], [ 'aria-hidden-focus' ] ]
done board/task/T-201
--- kiểm tra lại từng phím từ Kanban và selector scoped settings
search focused true
2 #product/backlog 0
3 #product/sprint 0
4 #product/calendar 0
1 #product/board 0
? #product/board 1
native tooltip attr true
done keys
comment max 1500
done reply
invite revoke change
done settings
```

## GAP-030 · keyboard drag với filter

Chromium 1440×900 · #product/board · searchbox T-201 · Space → ArrowLeft → Space.

```text
filtered rows 1 from review
to progress filter retained true
```
