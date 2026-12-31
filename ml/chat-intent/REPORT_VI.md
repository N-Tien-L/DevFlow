# Phân loại ý định câu hỏi cho trợ lý AI của DevFlow

Môn: Hệ thống thông minh. Nhóm: Tien Lam, Xuan Le. Ngày đo: 01/01/2027.

> **Trạng thái:** dữ liệu, huấn luyện và đánh giá đã hoàn thành, chạy lại được bằng `./run.sh`. Phần tích hợp vào DevFlow (mục 8) **đang thực hiện**, sẽ trình diễn ngày 09/01/2027.

## 1. Bài toán

Trợ lý AI của DevFlow nhận một câu chat rồi chọn một trong ba đường xử lý: chào lại (không gọi LLM), chia việc cho một tính năng mới, hoặc hỏi đáp về dự án. Bước chọn này hiện là một bộ biểu thức chính quy (regex), khi không khớp luật nào thì rơi về hỏi đáp.

Đợt audit ngày 29/12/2026 cho thấy điểm yếu: trên 36 câu cố ý chọn khó, regex chỉ đúng 16 câu. Mỗi lần chọn sai, người dùng nhận câu trả lời lạc đề và hệ thống vẫn tốn khoảng 2.250 token. Regex cũng không có khái niệm "câu ngoài lề".

**Đầu vào:** một câu tiếng Việt hoặc tiếng Anh, có thể không dấu, viết tắt, sai chính tả. **Đầu ra:** một trong bốn nhãn.

| Nhãn | Nghĩa | Ví dụ |
|---|---|---|
| `GREETING` | Chào hỏi, cảm ơn, hỏi về trợ lý | "bạn làm được gì?" |
| `PROJECT_QA` | Hỏi thông tin đã có trong dự án | "task tách module báo cáo đã xong chưa" |
| `TASK_BREAKDOWN` | Nhờ chia hoặc lên việc mới | "tách phần xác thực ra giúp mình" |
| `OUT_OF_SCOPE` | Không liên quan dự án | "cách nấu phở bò" |

Chỗ khó là hai nhãn giữa dùng chung từ vựng: "tách", "chia", "tạo task" xuất hiện cả trong câu hỏi lẫn câu nhờ.

## 2. Dữ liệu

DevFlow chưa có kho câu chat thật đã gắn nhãn, nên tập huấn luyện là **dữ liệu tổng hợp**: các mẫu câu viết tay có ô trống (tên tính năng, người, mã task, thời gian), soạn với sự hỗ trợ của trợ lý AI Claude.

| Tập | Số câu | Nguồn | Dùng để |
|---|---|---|---|
| Huấn luyện | 4.906 (223 họ mẫu câu) | Tổng hợp | Huấn luyện, chọn mô hình |
| Khoá trước | 160 (40 mỗi nhãn) | Viết và khoá bằng SHA-256 **trước** tập huấn luyện | Kiểm thử |
| Câu khó của audit | 36 | Audit 29/12/2026 | Kiểm thử |
| Test của repo | 194 | Unit test có sẵn của `ChatIntentClassifier` | Kiểm thử hồi quy |

- **Nhiễu:** một phần câu bị bỏ dấu, viết thường, viết tắt ("ko", "dc", "mk") hoặc sai một ký tự.
- **Câu bẫy:** nhiều câu hỏi chứa động từ chia việc, ví dụ "ai chia task đăng nhập vậy".
- **Chống rò rỉ:** câu huấn luyện giống một câu kiểm thử từ 0,8 trở lên (Jaccard trên cụm 3 ký tự) bị loại.

## 3. Phương pháp

Mọi câu được chuẩn hoá giống mã Java hiện có: chữ thường, bỏ dấu, gộp khoảng trắng.

| Mô hình | Đặc trưng | Loại |
|---|---|---|
| Naive Bayes | TF-IDF từ 1–2 | ML |
| Logistic Regression | TF-IDF từ 1–2 | ML |
| Logistic Regression | TF-IDF ký tự 2–5 | ML |
| **Linear SVM** [1] | TF-IDF từ 1–2 và ký tự 2–5 | ML |
| fastText [2] | Trung bình embedding của n-gram băm | DL |
| CNN ký tự [3][4] | Embedding ký tự, tích chập 3/5/7/11 | DL |
| BiGRU ký tự | Embedding ký tự, GRU hai chiều | DL |

Cả bảy mô hình huấn luyện từ đầu trên CPU, không dùng trọng số có sẵn. TF-IDF cho cụm từ $t$ trong câu $d$ là $(1+\ln tf_{t,d})\cdot(\ln\frac{1+N}{1+df_t}+1)$, sau đó chuẩn hoá L2. SVM học cho mỗi nhãn một siêu phẳng và chọn nhãn có $w_k^\top x+b_k$ lớn nhất.

**Chọn mô hình** bằng cross-validation 5 phần, chia theo họ mẫu câu: mọi câu sinh từ một họ nằm trọn trong một phần, nên mô hình luôn bị kiểm bằng cách nói chưa gặp. Chia ngẫu nhiên từng câu sẽ cho điểm cao ảo.

## 4. Kết quả chọn mô hình

| Mô hình | Accuracy | Macro-F1 (± độ lệch chuẩn) |
|---|---|---|
| Naive Bayes, từ | 0,730 | 0,691 ± 0,041 |
| Logistic Regression, từ | 0,748 | 0,743 ± 0,044 |
| Logistic Regression, ký tự | 0,776 | 0,771 ± 0,042 |
| **Linear SVM, từ + ký tự** | **0,810** | **0,803 ± 0,031** |
| fastText | 0,741 | 0,730 ± 0,032 |
| CNN ký tự | 0,763 | 0,764 ± 0,013 |
| BiGRU ký tự | 0,738 | 0,740 ± 0,017 |

SVM được chọn từ bảng này, trước khi mở tập kiểm thử. Mạng nơ-ron không thắng, điều hợp lý với vài nghìn câu ngắn và không có embedding huấn luyện trước. Phần lớn lỗi nằm ở `OUT_OF_SCOPE`, vì chủ đề ngoài lề là vô hạn.

Ở vòng đầu, với 133 họ mẫu câu, macro-F1 của SVM là 0,719. Sau khi thêm 90 họ mới, chủ yếu cho `OUT_OF_SCOPE`, con số là 0,803. Hai vòng không chia phần giống hệt nhau nên chỉ nên đọc như một xu hướng.

## 5. Kết quả kiểm thử

So sánh ba cách định tuyến. **Kết hợp** nghĩa là tin regex khi có luật khớp, chỉ hỏi mô hình khi regex rơi về mặc định. Để công bằng với regex vốn không có nhãn ngoài lề, `OUT_OF_SCOPE` được tính là đi đường hỏi đáp.

![Tỉ lệ định tuyến đúng](results/routing_accuracy.png)

| Tập | Regex hiện tại | Mô hình SVM | Kết hợp |
|---|---|---|---|
| Khoá trước (160) | 55,6% | **97,5%** | 91,9% |
| Câu khó của audit (36) | 83,3% | **100%** | 88,9% |
| Test của repo (194) | **100%** | 90,2% | 95,4% |

- Trên tập khoá trước, SVM đúng 70 câu mà regex sai và sai 3 câu mà regex đúng (McNemar [5], p < 0,001).
- Tính đủ bốn nhãn, SVM đạt accuracy 96,9% và macro-F1 0,969 trên tập này.
- Mỗi câu mất khoảng 0,7 ms trên CPU laptop (bản Python), rất nhỏ so với 2,5–6 giây của một lượt LLM.
- Regex trước đợt vá cuối tháng 12 đúng 16/36 câu khó (44,4%), khớp với số trong audit.

![Ma trận nhầm lẫn của SVM trên tập khoá trước](results/confusion.png)

## 6. Đọc các con số này thế nào

**97,5% là con số lạc quan.** Tập khoá trước được viết trước, và phân nửa số câu có độ tương đồng dưới 0,34 với tập huấn luyện, nhưng cả hai cùng một nguồn soạn. Tập này cũng gần như không có câu chào đơn giản như "xin chào", loại câu regex làm đúng, nên 55,6% là bất lợi cho regex.

**100% của regex trên test của repo cũng là lạc quan**, vì regex đã được chỉnh cho đến khi qua hết các test đó. Các câu này và 36 câu audit cũng đã được đọc trước khi viết mẫu huấn luyện, dù câu giống đã bị lọc.

**Thay hẳn regex bằng mô hình là không nên.** Mô hình làm sai 19 câu trong test của repo mà regex đang đúng, ví dụ "List my subtasks" và "Ai chia nhỏ task thanh toán?". Cách kết hợp chỉ còn sai 9 câu, trong đó có câu mơ hồ như "breakdown" và "hello-world", và không làm hỏng câu nào regex đang đúng ở hai tập còn lại.

Ước lượng thận trọng cho mô hình là từ **80%** (cách nói hoàn toàn mới) đến **90%** (test của repo). Con số đáng tin nhất sẽ đến từ câu do người thật viết, xem mục 9.

## 7. Phân tích lỗi

| Câu | Đúng | Kết quả | Lý do |
|---|---|---|---|
| "what is a binary search tree" | Ngoài lề | SVM: hỏi đáp | Khung "what is a…" giống câu hỏi về dự án |
| "Has Alice split checkout into 3 subtasks?" | Hỏi đáp | SVM: chia việc | "split … into subtasks" lấn át dấu hiệu câu hỏi |
| "bạn tên gì vậy" | Chào hỏi | Kết hợp: hỏi đáp | Luật câu hỏi của regex khớp trước, mô hình không được hỏi |
| "Help me plan the week" | Hỏi đáp | Kết hợp: chia việc | Khác "help me plan Google login" chỉ ở nghĩa của danh từ |

TF-IDF không nắm được thứ tự từ ở xa và nghĩa của từ. Đây là giới hạn của phương pháp.

## 8. Tích hợp vào DevFlow (đang thực hiện)

```
Câu chat ──> Regex ──(có luật khớp)──────────────> đường xử lý
               └──(không khớp)──> SVM ──(đủ chắc)──> đường xử lý
                                   └──(không chắc)──> hỏi đáp như hiện nay
```

1. Xuất từ điển và trọng số SVM (17.782 đặc trưng, bốn nhãn) ra một tệp tài nguyên của module `ai`.
2. Viết phần suy luận bằng Java thuần: tách n-gram, TF-IDF, nhân ma trận. Không thêm dịch vụ Python, không thêm thư viện.
3. Kiểm chứng Java và Python cho cùng kết quả trên mọi câu kiểm thử.
4. Gọi mô hình trong `ChatStreamService` sau regex, có cờ bật tắt. Câu ngoài lề trả lời có sẵn, không gọi LLM.
5. Đếm số lần mỗi nhánh được dùng qua Micrometer, không ghi nội dung câu chat.

Ngưỡng "đủ chắc" chưa được chọn. Nó sẽ được chọn trên cross-validation, không trên tập kiểm thử.

## 9. Hạn chế và việc tiếp theo

- Dữ liệu huấn luyện là tổng hợp. Việc đầu tiên là thu khoảng 100 câu từ ít nhất hai người chưa xem dữ liệu (`data/human_test.txt`) và chấm lại.
- Phương án kết hợp được định nghĩa sau khi xem kết quả trên các tập kiểm thử, nên cần được xác nhận trên tập câu mới đó.
- Mỗi câu được phân loại độc lập. Câu nối tiếp như "thế còn Minh Anh?" cần ngữ cảnh.
- Hướng nâng cấp là tinh chỉnh một mô hình ngôn ngữ nhỏ đã huấn luyện trước như PhoBERT [6], để hiểu nghĩa từ và nhận câu ngoài lề tốt hơn [7].

## Tài liệu tham khảo

1. C. Cortes, V. Vapnik. *Support-Vector Networks*. Machine Learning, 1995.
2. A. Joulin và cộng sự. *Bag of Tricks for Efficient Text Classification*. EACL, 2017.
3. Y. Kim. *Convolutional Neural Networks for Sentence Classification*. EMNLP, 2014.
4. X. Zhang, J. Zhao, Y. LeCun. *Character-level Convolutional Networks for Text Classification*. NeurIPS, 2015.
5. Q. McNemar. *Note on the sampling error of the difference between correlated proportions or percentages*. Psychometrika, 1947.
6. D. Q. Nguyen, A. T. Nguyen. *PhoBERT: Pre-trained language models for Vietnamese*. Findings of EMNLP, 2020.
7. S. Larson và cộng sự. *An Evaluation Dataset for Intent Classification and Out-of-Scope Prediction*. EMNLP, 2019.
