# Spec Delta

## Purpose

Decide for each chat message, without a model call, whether it is a greeting, a question about the project or a request to break work into tasks.

## ADDED Requirements

### Requirement: Common ways to ask for a task breakdown
The chat SHALL answer common Vietnamese and English requests to plan or list new work with task proposals. This covers at least "phân task", "lên task", "lập danh sách công việc", "lên kế hoạch" and "lập kế hoạch" for a feature, "tạo cho tôi vài task", "viết các đầu việc", "plan the work" and "help me plan". It SHALL work with and without Vietnamese accents and after a polite opening.

#### Scenario: Vietnamese request
- **WHEN** a member sends "Phân task: thêm chức năng hoàn tiền cho đơn hàng", "Lên task cho tính năng đăng nhập Google" or "giup toi len ke hoach lam tinh nang hoan tien"
- **THEN** the chat answers with a task proposal

#### Scenario: English request
- **WHEN** a member sends "Plan the work for a refund feature" or "Help me plan Google login"
- **THEN** the chat answers with a task proposal

#### Scenario: Nothing is created without a click
- **WHEN** a member sends "Phân task T-017 cho Minh Anh", which asks for an assignment that the chat cannot make
- **THEN** no task is created or changed

### Requirement: Questions about existing work stay questions
A message that asks about existing tasks or plans SHALL be answered as a project question even when it contains words of a breakdown request.

#### Scenario: Who, whether and which
- **WHEN** a member sends "Ai tạo task VNPay?", "Cho hỏi ai tạo task VNPay vậy?", "Có nên tách task T-017 không?" or "Nhóm tạo task mới nào trong tuần này?"
- **THEN** the chat answers a project question and makes no proposal

#### Scenario: Question about a task whose title starts like a request
- **WHEN** a member sends "Lên kế hoạch demo đến đâu rồi?", "Viết task API ai phụ trách?" or "Lên task VNPay bị chặn không?"
- **THEN** the chat answers a project question and makes no proposal

#### Scenario: Favour asked of the assistant by name
- **WHEN** a member sends "AI tạo task giúp tôi cho tính năng login"
- **THEN** it is a breakdown request, although "AI" without accents reads like the Vietnamese word for "who"

#### Scenario: Question about a plan
- **WHEN** a member sends "Kế hoạch sprint này là gì?" or "What is the plan for this sprint?"
- **THEN** the chat answers a project question

#### Scenario: Message that matches nothing
- **WHEN** a message matches no pattern
- **THEN** it is answered as a project question, as before
