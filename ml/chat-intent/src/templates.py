"""Hand-written utterance templates. One template is one family, and a family never spans two folds."""

SLOTS = {
    "fv": ["thanh toán VNPay", "đăng nhập Google", "giỏ hàng", "hoàn tiền", "quên mật khẩu", "tìm kiếm sản phẩm",
           "xuất báo cáo Excel", "thông báo email", "phân quyền người dùng", "trang quản trị", "đánh giá sản phẩm",
           "tích điểm", "theo dõi đơn hàng", "hồ sơ cá nhân", "tải ảnh lên", "lịch sử giao dịch", "chat hỗ trợ",
           "đặt lịch hẹn", "đồng bộ dữ liệu", "webhook GitHub", "biểu đồ burndown", "nhập kho", "duyệt đơn nghỉ",
           "đa ngôn ngữ", "ghi log hệ thống", "phân trang", "quản lý khách hàng", "in hoá đơn", "mời thành viên",
           "sao lưu dữ liệu"],
    "fe": ["OAuth login", "the checkout flow", "refunds", "password reset", "product search", "Excel export",
           "email notifications", "role permissions", "the admin page", "product reviews", "loyalty points",
           "order tracking", "user profiles", "image upload", "payment history", "live chat", "calendar booking",
           "data sync", "GitHub webhooks", "the burndown chart", "inventory import", "rate limiting", "audit logs",
           "pagination", "invoice printing", "member invites", "nightly backups", "the settings page"],
    "p": ["Minh Anh", "Nam", "Quốc Bảo", "Hương", "Tuấn", "Linh", "Đức", "Thảo", "Khoa", "Vy", "Alice", "Bob",
          "Phúc", "Trang"],
    "id": ["T-012", "T-045", "T-088", "T-131", "#27", "T-203", "DEV-19", "T-066"],
    "tv": ["hôm nay", "hôm qua", "tuần này", "tuần trước", "sprint này", "sprint trước", "tháng này", "sáng nay"],
    "te": ["today", "yesterday", "this week", "last week", "this sprint", "last sprint", "this month"],
    "n": ["3", "4", "5", "6", "vài", "mấy"],
    "ne": ["3", "4", "5", "a few", "several", "six"],
    "sv": ["đang làm", "chờ review", "bị chặn", "chưa bắt đầu", "đã xong", "quá hạn"],
    "se": ["in progress", "in review", "blocked", "not started", "done", "overdue"],
    "w": ["task", "việc", "công việc", "subtask", "đầu việc", "nhiệm vụ"],
    "me": ["mình", "tôi", "em", "tui", "nhóm mình"],
    "city": ["Sài Gòn", "Đà Lạt", "Huế", "Cần Thơ", "Paris", "New York", "Seoul", "Hải Phòng"],
    "topic": ["bóng đá", "lịch sử thế giới", "vũ trụ", "ca nhạc", "du lịch", "chứng khoán", "sức khoẻ", "tình yêu"],
    "topice": ["football", "world history", "space", "pop music", "travel", "stocks", "fitness", "dating"],
    "lang": ["Python", "Java", "C++", "JavaScript", "SQL", "Go"],
    "food": ["bún bò", "bánh xèo", "cơm tấm", "pizza", "lẩu thái", "sushi"],
}

GREETING = """
xin chào|chào bạn|chào|alo|hello|hi|hey|chào bot nhé|chào mọi người|xin chào trợ lý|chào AI|hello bot|hi there
chào buổi sáng|chào buổi chiều|chào buổi tối|good morning|good afternoon|good evening|buổi sáng vui vẻ
hello everyone|hey team|hi DevFlow|xin chào DevFlow|hey buddy|greetings
alo alo|alo bot ơi|bot ơi|trợ lý ơi|em ơi|ad ơi|ê|này bot
hé lô|hello nha|hi hi|chào chào|hii|heyy|hellooo
chào em, em khoẻ không|bạn khoẻ không|hôm nay bạn thế nào|how are you|how's it going|what's up
cảm ơn|cảm ơn nhé|cảm ơn em|cám ơn bạn nha|thank you|thanks|tks bot|thank you so much|thanks for the help
cảm ơn vì đã giúp {me}|cảm ơn, {me} hiểu rồi|ok thanks, got it|vâng cảm ơn ạ|dạ em cảm ơn
tạm biệt nhé|bye|goodbye|see you later|hẹn gặp lại|mai gặp lại nha|{me} đi đây, bye|chào tạm biệt
ngủ ngon nhé|chúc ngủ ngon bot|have a nice day|chúc một ngày vui vẻ|cuối tuần vui vẻ nhé|have a good weekend
bạn làm được gì|bạn làm được những gì|em làm được gì|trợ lý này làm được gì vậy|bot có chức năng gì
bạn giúp được gì cho {me}|bạn hỗ trợ được những việc gì|{me} có thể hỏi bạn những gì|hỏi bạn cái gì cũng được à
what are you able to do|what can I ask you|what do you do|how do you work|what are your features
bạn là ai vậy|em là bot hay người|bạn là AI à|are you a bot|are you human|what is your name|tên bạn là gì
giới thiệu về bạn đi|introduce yourself|tell me about yourself|bạn tự giới thiệu đi
cách sử dụng chatbot này|dùng bot này thế nào|how do I use this assistant|help|trợ giúp|hướng dẫn sử dụng bot
giỏi quá|tốt lắm|good job|well done|awesome|perfect|cool|bot xịn quá|quá đỉnh|tuyệt vời
ok bạn|oke|okay|vâng|dạ|ừm|được rồi|rồi ok|got it|I see|hiểu rồi|đã rõ
xin lỗi nhé|sorry|my bad|xin lỗi bạn, bấm nhầm|gửi nhầm rồi|ignore that|bỏ qua câu trên đi
bạn còn đó không|còn ở đó không|you there?|anyone here|có nghe {me} nói không|bot còn sống không
rất vui được gặp bạn|vui được làm quen|nice meeting you|pleased to meet you
haha|hihi|kkk|lol|vui ghê
chào buổi sáng trợ lý, hôm nay thế nào|good morning, how are you|hello, nice to see you|hi bot, how's your day
test|thử thôi|testing|alo thử thử
chúc mừng năm mới|happy new year|merry christmas|chúc mừng giáng sinh
"""

PROJECT_QA = """
ai đang làm {w} {fv}|ai phụ trách {fv}|ai được giao {id}|{fv} do ai làm vậy|{id} của ai
{p} đang làm gì|{p} làm được gì {tv}|{p} còn bao nhiêu {w}|{p} có đang bận không|khối lượng công việc của {p} thế nào
còn bao nhiêu {w} chưa xong|có mấy {w} {sv}|số lượng {w} {sv} {tv}|đếm số {w} {sv}
{w} nào {sv}|những {w} nào {sv} {tv}|liệt kê {w} {sv}|cho {me} xem các {w} {sv}|có {w} nào {sv} không
hạn của {id} là khi nào|khi nào {fv} phải xong|deadline {fv} là ngày nào|bao giờ tới hạn {id}|{id} có kịp hạn không
trạng thái của {id}|{id} tới đâu rồi|{fv} làm đến đâu rồi|tiến độ {fv} thế nào|{fv} xong chưa|{id} xong chưa vậy
tóm tắt tiến độ {tv}|tình hình {tv} ra sao|báo cáo tiến độ sprint|tổng kết {tv} giúp {me}|dự án đang thế nào rồi
{me} nên làm gì trước {tv}|{tv} {me} có {w} gì|{w} của {me} {tv}|việc nào cần ưu tiên|{me} còn {w} nào không
sprint này kết thúc khi nào|sprint hiện tại còn gì|mục tiêu sprint này là gì|sprint có kịp không|còn mấy ngày hết sprint
CI của {id} có lỗi không|sao build bị lỗi|pipeline {tv} có pass không|lỗi CI gần nhất là gì|test nào đang fail
PR nào đang mở|PR của {p} đã merge chưa|{tv} có những PR nào được merge|commit nào liên quan {id}|ai review PR {id}
rủi ro của {id} là gì|{w} nào có nguy cơ trễ|dự án có rủi ro gì|{w} nào rủi ro cao
{w} chia nhỏ {fv} đã xong chưa|{w} tách {fv} do ai làm|{id} đã được chia nhỏ chưa|{fv} đã được tách thành {w} chưa
ai đã tạo {w} {fv}|ai chia {w} {fv} vậy|{p} tạo {w} nào {tv}|{tv} nhóm tạo thêm {w} gì|ai lên kế hoạch cho {fv}
đã lên kế hoạch cho {fv} chưa|kế hoạch cho {fv} tới đâu rồi|lên kế hoạch {fv} xong chưa|có nên tách {id} không
{id} có những subtask nào|{fv} gồm những {w} nào rồi|subtask của {id}|{id} còn mấy subtask
{id} bị chặn bởi cái gì|tại sao {id} bị trễ|vì sao {fv} chưa xong|có gì cản trở {fv} không
{tv} có gì mới|có cập nhật gì về {fv} không|{tv} ai làm gì|hoạt động gần đây của nhóm
{w} nào chưa giao cho ai|ai đang rảnh|ai nhiều việc nhất|phân công của {p}|danh sách {w} của {p}
mô tả của {id} là gì|nội dung {id}|{id} nói về cái gì|độ ưu tiên của {id}|cho {me} chi tiết {id}
nhóm có bao nhiêu thành viên|ai là quản lý dự án|trong nhóm có những ai|board này có mấy cột
{w} {fv} ở cột nào|{w} {fv} đang ở đâu|tìm {w} về {fv}|có {w} nào liên quan đến {fv}
who is working on {fe}|who owns {id}|who is assigned to {fe}|whose task is {id}
what is {p} working on|what did {p} do {te}|how many tasks does {p} have|is {p} overloaded
how many tasks are {se}|which tasks are {se}|list tasks that are {se}|show {se} tasks|any {se} tasks {te}|count {se} tasks
when is {id} due|when will {fe} be finished|what is the deadline for {fe}|is {id} going to be late
what is the status of {id}|how is {fe} going|is {fe} done|has {id} been completed|progress on {fe}
summarize {te}|give me a project summary|what happened {te}|how are we doing {te}|status report for {te}
what should I work on {te}|what are my tasks|what is my top priority|do I have anything due {te}|my open tasks
when does the sprint end|what is left in this sprint|what is the sprint goal|will we finish the sprint on time
why did the build fail|is CI green|which tests are failing|what was the last CI error|did the pipeline for {id} pass
which PRs are open|was the PR for {fe} merged|what was merged {te}|which commits belong to {id}|who reviewed {id}
which tasks are at risk|what is the risk of {id}|what could delay the release
did we split {fe}|who created the subtasks for {fe}|has {fe} been broken down already|was {id} split into subtasks
who planned {fe}|is the plan for {fe} ready|what subtasks does {id} have|show the breakdown of tasks by status
why is {id} blocked|what is blocking {fe}|what is holding up {id}
which tasks are unassigned|who is free|who has the most work|what is in the backlog
what is {id} about|describe {id}|find tasks about {fe}|which column is {fe} in|who is on the team
thống kê {w} theo trạng thái|tỉ lệ hoàn thành {tv}|bao nhiêu phần trăm {w} đã xong|velocity của nhóm
còn {fv} thì sao|thế còn {p}|vậy {id} thì sao|what about {p}|and {fe}?
"""

TASK_BREAKDOWN = """
chia nhỏ {fv}|chia nhỏ tính năng {fv} giúp {me}|hãy chia nhỏ {fv} thành {n} {w}|chia nhỏ {w} {fv}
chia task cho {fv}|chia {w} làm {fv}|chia việc phần {fv} cho {me} với|chia {fv} ra nhiều {w}
tách {fv} thành {n} {w}|tách nhỏ {fv}|tách yêu cầu {fv} thành các {w}|tách giúp {me} {fv} ra từng phần
tạo {w} cho {fv}|tạo {n} {w} cho tính năng {fv}|tạo giúp {me} các {w} làm {fv}|tạo thêm {n} {w} cho {fv}
phân rã {fv}|phân rã yêu cầu {fv} thành {w}|phân task {fv}|phân task: thêm {fv}|phân {n} task cho {fv}
lên task cho {fv}|lên danh sách {w} để làm {fv}|lên {n} task cho {fv} giúp {me}|lên đầu việc cho phần {fv}
lập kế hoạch làm {fv}|lên kế hoạch xây dựng {fv}|giúp {me} lên kế hoạch cho {fv}|lập kế hoạch triển khai {fv} giúp {me}
gợi ý {w} cho {fv}|gợi ý cách chia {fv}|gợi ý {n} {w} để làm {fv}|đề xuất {w} cho {fv}|đề xuất cách tách {fv}
muốn làm {fv} thì cần những {w} gì|để có {fv} cần làm những gì|tính năng {fv} cần những bước nào|làm {fv} thì gồm những việc gì
{me} muốn làm {fv}, bắt đầu từ đâu|{me} cần thêm {fv}, chia task giúp|{me} định làm {fv}, tạo {w} giúp với
{me} được giao phần {fv}, giúp {me} chia ra|sắp làm {fv}, cho {me} danh sách {w}|khách yêu cầu {fv}, lên {w} giúp {me}
viết các {w} cho {fv}|viết {n} task cho {fv}|soạn {w} cho {fv}|liệt kê những việc phải làm để có {fv}
bạn có thể chia {fv} thành {w} không|bạn tạo giúp {me} {w} cho {fv} được không|AI chia {fv} giúp {me} được không
{fv} lớn quá, chia ra giúp {me}|phần {fv} hơi phức tạp, tách nhỏ giúp|{id} to quá, tách ra {n} {w}
chia {id} thành {n} {w}|tách {id} ra giúp {me}|tạo subtask cho {id}|gợi ý subtask cho {id}
yêu cầu: {fv}. hãy tạo {w}|tính năng mới: {fv}, cần các {w} nào|thêm {fv}: chia việc giúp {me}
người dùng muốn {fv}, tạo {w} từ yêu cầu này|từ mô tả này tạo {w}: {fv}|biến yêu cầu {fv} thành các {w}
xây dựng lộ trình làm {fv}|các bước để triển khai {fv}|cần làm gì để hoàn thành {fv}|quy trình làm {fv} gồm các {w} nào
break down {fe}|break {fe} down into subtasks|can you break down {fe} for me|please break down {fe} into {ne} tasks
split {fe} into {ne} tasks|split up {fe}|split {id} into subtasks|could you split {fe} for us
create tasks for {fe}|create {ne} subtasks for {fe}|generate tasks for {fe}|generate a task list for {fe}
decompose {fe}|subdivide {fe}|divide {fe} into smaller tasks|cut {fe} into small pieces of work
suggest subtasks for {fe}|propose a breakdown for {fe}|recommend tasks for building {fe}|suggest how to split {fe}
plan the work for {fe}|help me plan {fe}|make a plan to build {fe}|plan out {fe} for the team
what tasks do we need for {fe}|what do we need to do to build {fe}|what steps are needed for {fe}|how should we split {fe}
I want to build {fe}, where do I start|we need {fe}, create the tasks|I have to implement {fe}, break it down
turn {fe} into tasks|convert this requirement into tasks: {fe}|turn {id} into {ne} subtasks
{fe} is too large, split it|{id} is huge, break it up|this is a big feature, help me divide it: {fe}
draft tasks for {fe}|write the tickets for {fe}|write up the work items for {fe}|list the steps to implement {fe}
new feature: {fe}. create subtasks|add {fe}: what tasks are required|as a user I want {fe}, make tasks for it
how can I break down {fe}|how do I split {fe} into tasks|what is a good way to divide {fe}
"""

OUT_OF_SCOPE = """
thời tiết {city} hôm nay|{city} có lạnh không|mai {city} có nắng không|nhiệt độ ở {city}|dự báo thời tiết {tv}
kể {me} nghe một câu chuyện|kể chuyện ma đi|nói gì đó vui đi|đố vui đi|hát một bài đi
viết thơ về {topic}|viết bài văn về {topic}|viết một đoạn văn tả {city}|viết lời chúc sinh nhật|viết caption facebook
giá {food} bao nhiêu|giá xăng {tv}|tỉ giá đô la hôm nay|giá nhà ở {city}|giá iphone mới
dịch sang tiếng Anh giúp {me}: con mèo|"xin lỗi" tiếng Hàn nói sao|dịch đoạn này sang tiếng Pháp|từ "apple" nghĩa là gì
cách làm {food}|công thức nấu {food}|ăn {food} có béo không|quán {food} ngon ở {city}|trưa nay ăn {food} hay cơm
thủ đô của Pháp là gì|ai phát minh ra bóng đèn|núi nào cao nhất thế giới|dân số {city} là bao nhiêu|ai là vua đầu tiên
kết quả bóng đá {tv}|tối nay có trận nào|ai vô địch ngoại hạng Anh|đội tuyển Việt Nam đá khi nào
25 nhân 4 bằng bao nhiêu|giải phương trình bậc hai|căn bậc hai của 81|đạo hàm của x bình phương
có nên mua vàng không|nên đầu tư gì {tv}|cổ phiếu nào đáng mua|làm sao để giàu
gợi ý phim về {topic}|gợi ý sách về {topic}|nghe nhạc gì bây giờ|phim nào đang hot|game nào hay
viết hàm {lang} đảo chuỗi|viết code {lang} sắp xếp mảng|code {lang} đọc file csv|sửa lỗi cú pháp {lang} giúp {me}
{lang} là gì|so sánh {lang} và Rust|học {lang} bắt đầu từ đâu|{lang} dùng để làm gì|REST API là gì|docker là gì
giải thích con trỏ trong C|thuật toán Dijkstra hoạt động thế nào|đệ quy là gì|machine learning là gì
đặt bàn nhà hàng ở {city}|đặt xe đi {city}|đặt khách sạn {city} giúp {me}|mua vé xem phim
đi {city} chơi gì|du lịch {city} mùa nào đẹp|từ {city} đi Huế mất bao lâu|{city} có gì đẹp
đau đầu uống thuốc gì|bị cảm nên làm gì|làm sao để ngủ ngon|tập gym thế nào cho hiệu quả
người yêu giận phải làm sao|{me} buồn quá|tư vấn tình cảm cho {me}|có nên nghỉ việc không
mấy giờ rồi|hôm nay là thứ mấy|bao giờ đến tết|năm nay là năm con gì|{city} bây giờ mấy giờ
tin tức {tv}|tin mới về {topic}|có gì hot trên mạng|nói về {topic} đi|bạn nghĩ gì về {topic}
viết đơn xin việc|viết CV giúp {me}|làm bài tập toán giúp {me}|tóm tắt truyện Kiều|viết bài luận tiếng Anh
weather in {city}|will it rain in {city} tomorrow|is it hot in {city}|temperature today
tell me a story|sing me a song|say something funny|give me a riddle
write a poem about {topice}|write an essay on {topice}|write a birthday message|write a love letter
translate hello to Spanish|how do you say thanks in Korean|what does serendipity mean|translate this into German
how to make {food}|best {food} in {city}|recipe for {food}|is {food} healthy
who is the president of France|who invented the telephone|how far is the moon|what is the largest ocean|when did world war two end
who won the game last night|latest news about {topice}|what do you think about {topice}|talk about {topice}
what is 15 times 12|solve this equation|integral of sin x|convert 10 miles to km
write a {lang} function to reverse a string|write {lang} code to sort a list|fix my {lang} syntax error
what is {lang}|{lang} vs Rust|how do I learn {lang}|explain recursion|how does a hash map work|what is kubernetes
book a flight to {city}|find me a hotel in {city}|order some {food}|call me a taxi
recommend a movie about {topice}|suggest a song|what game should I play|good books on {topice}
should I buy gold|which stock should I pick|how can I get rich|bitcoin price
I have a headache what should I take|how to sleep better|how do I lose weight|best workout for beginners
what time is it|what day is today|how many days until Christmas|set an alarm for 7am
write my resume|do my homework|summarize Romeo and Juliet|write a cover letter for me
"""

CLASSES = {"GREETING": GREETING, "PROJECT_QA": PROJECT_QA, "TASK_BREAKDOWN": TASK_BREAKDOWN,
           "OUT_OF_SCOPE": OUT_OF_SCOPE}

# Second round: written after reading cross-validation errors only.
CLASSES["OUT_OF_SCOPE"] += """
con mèo sống được bao lâu|cá voi có phải là cá không|loài chó nào thông minh nhất|khủng long tuyệt chủng khi nào
nước nào đông dân nhất|nước nào có diện tích lớn nhất|sông nào dài nhất|sa mạc nào rộng nhất|đảo nào lớn nhất
ai viết truyện Kiều|ai vẽ bức Mona Lisa|ai là người giàu nhất thế giới|ai sáng lập Microsoft|ai đóng vai Iron Man
chiến tranh thế giới thứ nhất năm nào|vua Hùng là ai|nhà Nguyễn có mấy đời vua|cách mạng tháng tám diễn ra thế nào
trái đất nặng bao nhiêu|ánh sáng đi nhanh thế nào|tại sao bầu trời màu xanh|vì sao có thuỷ triều|sao hoả có nước không
nấu cơm bao nhiêu nước|luộc trứng mấy phút|ướp thịt nướng thế nào|pha cà phê sao cho ngon|làm bánh bông lan cần gì
điện thoại nào chụp ảnh đẹp|nên mua laptop nào|tai nghe nào tốt|xe máy nào tiết kiệm xăng|iphone hay samsung
sửa máy giặt thế nào|điều hoà không mát phải làm sao|thay bóng đèn ở đâu rẻ|cách tẩy vết mực trên áo
học tiếng Anh thế nào cho nhanh|cách nhớ từ vựng|đại học nào tốt nhất|thi IELTS mất bao nhiêu tiền|du học nước nào rẻ
tử vi hôm nay|cung sư tử hợp với ai|xem bói cho {me}|số may mắn hôm nay|nằm mơ thấy rắn là điềm gì
nên đặt tên con là gì|quà sinh nhật cho bạn gái|tổ chức đám cưới ở đâu|mặc gì đi phỏng vấn|kiểu tóc nào hợp mặt tròn
lãi suất ngân hàng nào cao|vay mua nhà thế nào|thuế thu nhập tính ra sao|làm thẻ tín dụng ở đâu|đổi tiền đô ở đâu
luật giao thông mới có gì|vượt đèn đỏ phạt bao nhiêu|làm hộ chiếu cần giấy tờ gì|đăng ký kết hôn ở đâu
lời bài hát lạc trôi|ca sĩ nào hát bài này|{me} muốn nghe nhạc buồn|ai đoạt giải oscar|tập mới của one piece
messi ghi bao nhiêu bàn|luật việt vị là gì|lịch thi đấu sea games|ronaldo bao nhiêu tuổi|cách chơi cầu lông
đổi 100 đô ra tiền việt|5 dặm là bao nhiêu km|một tấn bằng mấy kg|20 phần trăm của 350|tính diện tích hình tròn
{lang} có những kiểu dữ liệu nào|viết vòng lặp trong {lang}|cách cài {lang} trên windows|{lang} ra đời năm nào
sự khác nhau giữa stack và queue|big O là gì|tcp khác udp thế nào|hệ điều hành là gì|giải thích mô hình MVC
viết giúp {me} câu truy vấn lấy top 10|viết script tải ảnh từ web|viết regex kiểm tra số điện thoại|tạo web tĩnh bằng html
css căn giữa div thế nào|git rebase là gì|linux xem dung lượng ổ đĩa|cách nén file zip|cài docker trên ubuntu
đọc báo cho {me} nghe|bật đèn phòng khách|gọi điện cho mẹ|nhắc {me} uống nước lúc 3 giờ|hẹn giờ 10 phút|mở youtube
sửa lỗi chính tả đoạn văn này|viết lại câu này cho hay hơn|kiểm tra ngữ pháp giúp {me}|viết bài đăng bán hàng
tổng thống nga là ai|chính sách thuế của mỹ|bầu cử khi nào|chiến sự thế nào rồi|bạn ủng hộ đảng nào
ý nghĩa cuộc sống là gì|có ma không|người ngoài hành tinh có thật không|chúa có tồn tại không|hạnh phúc là gì
vẽ cho {me} con mèo|tạo ảnh hoàng hôn|thiết kế logo giúp {me}|làm video tiktok thế nào|chỉnh ảnh cho đẹp
how long do cats live|is a whale a fish|what is the fastest animal|why do dogs bark|when did dinosaurs die
which country has the most people|what is the longest river|where is Iceland|what language do they speak in Brazil
who wrote Hamlet|who painted the Mona Lisa|who is the richest man alive|who founded Microsoft|how old is Obama
why is the sky blue|how heavy is the earth|what is gravity|is there water on mars|how does photosynthesis work
how long to boil an egg|how do I bake bread|what goes well with salmon|how much sugar in a coke
which phone has the best camera|what laptop should I get|are electric cars worth it|iphone or android
how do I fix my dishwasher|how to remove a stain|how to change a tire|my wifi at home is slow
how can I learn English fast|which university is the best|how do I pass the exam|teach me some Spanish
what is my horoscope|what does my dream mean|pick a lucky number|flip a coin|roll a dice
gift ideas for my mom|what should I wear to a wedding|how do I ask someone out|names for a puppy
how do mortgages work|what is inflation|how much tax do I pay|best credit card|how to save money
who sang this song|lyrics of Yesterday|who won the oscar|when is the next season of the show|show me funny videos
what is the offside rule|how many goals did Messi score|when is the next olympics|rules of chess
convert 5 pounds to kilos|what is 20 percent of 350|square root of 144|how many seconds in a day
write a loop in {lang}|how to install {lang}|difference between stack and queue|what is big O notation|explain TCP
center a div in css|what is git rebase|how do I zip a folder in linux|write a sql query for the top 10 rows
turn on the lights|call my mom|remind me to drink water|open youtube|set a timer for ten minutes|read me the news
proofread this paragraph|rewrite this sentence|write an instagram caption|check my grammar|write a product ad
what is the meaning of life|do aliens exist|are ghosts real|who should I vote for|is there a god
draw me a cat|generate an image of a sunset|design a logo|make a meme
"""
CLASSES["PROJECT_QA"] += """
{tv} team có họp không|biên bản họp {tv}|ai vắng {tv}|{p} nghỉ {tv} à|lịch release là ngày nào
giúp {me} xem {id} với|{me} muốn biết {fv} tới đâu|cho hỏi {id} ai nhận|check giúp {me} {id}|xem hộ {me} tiến độ {fv}
bug {fv} đã fix chưa|còn bug nào nghiêm trọng không|bug {fv} ai xử lý|bao nhiêu bug mở {tv}|lỗi {fv} sửa xong chưa
{fv} đã deploy chưa|bản release gần nhất có gì|đã lên staging chưa|{fv} test xong chưa|{fv} có lên bản này không
{p} với {p} ai nhiều {w} hơn|{w} nào mất nhiều thời gian nhất|{w} nào lâu rồi chưa cập nhật|{w} nào cũ nhất
{w} tạo task mẫu của {p} xong chưa|{w} phân rã {fv} đang ở cột nào|bản kế hoạch {fv} ai duyệt|{fv} đã phân task chưa
{p} có tạo {w} cho {fv} không|{p} chia task {fv} chưa|{tv} có ai tách {id} không|đã tạo đủ {w} cho {fv} chưa
{w} được tạo {tv}|{w} mới tạo {tv} là gì|các {w} vừa chia nhỏ {tv}|những {w} tách từ {id}|{id} được tách từ đâu
dự án chậm mấy ngày|có cần dời hạn không|{tv} có kịp demo không|việc nào ảnh hưởng tới demo|tình trạng dự án
quy trình review của nhóm là gì|definition of done của board|cột nào đang tắc|cột nào nhiều {w} nhất|giới hạn WIP là bao nhiêu
can you check {id} for me|I want to know about {id}|let me see {fe} progress|look up {id}|give me details on {id}
is the {fe} bug fixed|how many bugs are open|any critical bugs|who is fixing {fe}|bugs reported {te}
was {fe} deployed|what is in the latest release|is {fe} on staging|has {fe} been tested|when do we ship
who finished the most tasks {te}|which task is the oldest|which tasks have not been updated|what changed since yesterday
is the task to split {fe} done|who approved the plan for {fe}|have the tasks for {fe} been created|did {p} break down {fe}
tasks created {te}|which subtasks came from {id}|what was split {te}|are there subtasks for {fe}|did anyone plan {fe}
are we behind schedule|will we make the demo|how much work is left|what is slowing us down|overall project health
which column has the most cards|what is our WIP limit|what is the review process|how many cards are on the board
người nào chưa có {w}|{p} hoàn thành mấy {w}|điểm story {tv}|estimate của {id} là mấy|{id} mấy điểm
comment mới nhất ở {id}|ai comment {id}|{id} có file đính kèm không|{id} nằm trong epic nào|{id} liên quan task nào
nhánh của {id} tên gì|commit gần đây của {p}|{p} push code khi nào|repo nào đang kết nối|build của {p} có lỗi không
latest comment on {id}|which epic is {id} in|how many points is {id}|which branch is {id} on|when did {p} last push
"""
CLASSES["TASK_BREAKDOWN"] += """
{fv} làm như nào, liệt kê từng {w} giúp {me}|những việc cần làm cho {fv}|các {w} cần thiết để xây {fv}|todo cho {fv}
{me} chưa biết chia {fv} sao cho hợp lý|chia {fv} sao cho {n} người cùng làm|nên tách {fv} thành mấy phần
cho {me} kế hoạch chi tiết để làm {fv}|vạch ra các bước làm {fv}|phác thảo {w} cho {fv}|dàn ý công việc cho {fv}
khách muốn có {fv}, team cần làm gì|sếp giao làm {fv}, chia ra giúp {me}|sprint tới làm {fv}, tạo sẵn {w} nhé
bổ sung {fv} vào hệ thống, cần {w} nào|nâng cấp {fv}, tạo {w}|refactor {fv}, chia {n} bước|viết lại {fv}, lên {w}
thêm {w} con cho {id}|sinh {n} subtask cho {id}|bẻ {id} ra nhỏ hơn|cắt {id} thành {n} phần|mổ xẻ {id} thành {w}
giao diện {fv} và API {fv}, chia task giúp|làm {fv} cả frontend lẫn backend, tách {w} giúp {me}
đây là yêu cầu: hệ thống phải có {fv}|user story: người dùng cần {fv}, chia {w}|đặc tả {fv}, tạo {w} từ đó
help us figure out the tasks for {fe}|what work is involved in {fe}|what is needed to ship {fe}|steps to add {fe}
give me a detailed plan to build {fe}|sketch the work for {fe}|map out {fe} into tasks|lay out the steps for {fe}
the client wants {fe}, what should we do|my boss asked for {fe}, split it up|next sprint we do {fe}, prepare tasks
upgrade {fe}, create the tasks|refactor {fe} in {ne} steps|rewrite {fe}, list the work|add {fe} to the app, plan it
add subtasks to {id}|generate {ne} subtasks for {id}|cut {id} into smaller parts|make {id} more granular
we have to do both UI and API for {fe}, divide it|break the epic for {fe} into stories|story to tasks: {fe}
"""
CLASSES["GREETING"] += """
happy birthday bot|chúc sức khoẻ|chúc may mắn|good luck|chúc team thành công|cheers
ok để {me} thử|để {me} xem đã|vậy thôi nhé|thế là đủ rồi|không cần nữa đâu|that is all|never mind|no thanks
đúng rồi|chính xác|không phải|yes|no|yep|nope|sure|đồng ý|ừ|chuẩn luôn
bạn dùng model gì|ai tạo ra bạn|who made you|are you ChatGPT|bạn có phải ChatGPT không|which model are you
bạn nói được tiếng Việt không|do you speak Vietnamese|nói tiếng Anh được không|can you speak English
bạn có giúp được {me} không|giúp {me} với|can you help me|I need help|{me} cần trợ giúp|help me please
tệ quá|dở quá|bot ngu quá|bad bot|you are wrong|sai rồi|trả lời chán thế|not helpful
chờ {me} chút|đợi tí|wait a second|hold on|một lát nhé|brb
lâu rồi không gặp|long time no see|{me} quay lại rồi|I'm back|{me} đây|it's me
"""
