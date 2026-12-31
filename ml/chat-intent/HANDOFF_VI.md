# Bàn giao: model phân loại ý định cho chat AI của DevFlow

Ngày 01/01/2027. Dành cho người nhận kiểm tra lại và đề xuất nâng cấp. Báo cáo nộp môn học là [REPORT_VI.md](REPORT_VI.md), tài liệu này nói thẳng hơn về phần chưa chắc.

## Tóm tắt

- **Định làm:** thêm một model tự train vào bước đoán ý định câu chat, để đạt tiêu chí môn Hệ thống thông minh. Demo ngày 09/01/2027.
- **Đã làm:** dựng dữ liệu, train và so 7 model, chấm trên 3 tập kiểm thử. Chưa tích hợp vào ứng dụng.
- **Đề xuất:** giữ regex, chỉ hỏi model (Linear SVM) khi không luật regex nào khớp.
- **Cần nhất lúc này:** khoảng 100 câu do người thật viết. Mọi số hiện có đều có thiên lệch.

## 1. Ta định làm gì

Chat AI hiện dùng [`ChatIntentClassifier`](../../backend/ai-impl/src/main/java/io/devflow/ai/internal/ChatIntentClassifier.java), một bộ regex, để chọn giữa chào hỏi, hỏi đáp dự án và chia task. Không khớp luật nào thì rơi về hỏi đáp. Audit 29/12/2026 đo được nó đúng 16/36 câu khó. Regex sau đó được vá lên 30/36, nhưng mỗi cách nói mới lại cần thêm luật.

Model nhận một câu tiếng Việt hoặc tiếng Anh và trả một trong bốn nhãn: `GREETING`, `PROJECT_QA`, `TASK_BREAKDOWN`, và nhãn mới `OUT_OF_SCOPE` (ngoài lề, để trả lời sẵn mà không gọi LLM).

## 2. Đã làm gì

1. Viết 160 câu kiểm thử và khoá bằng SHA-256, **trước** khi viết dữ liệu train.
2. Viết mẫu câu có ô trống, sinh ra 4.906 câu train từ 223 họ mẫu, thêm nhiễu không dấu, viết tắt, sai chính tả. Mẫu câu và nhãn do Claude soạn, chưa có người thứ hai duyệt nhãn.
3. Cross-validation 5 phần, chia theo họ mẫu câu, để chọn model.
4. Đọc lỗi cross-validation, thêm 90 họ mẫu, chạy lại. Chỉ có một vòng này.
5. Mở tập kiểm thử, chấm một lần, so với đúng class Java đang chạy thật.
6. Thấy điểm cao bất thường nên kiểm tra rò rỉ dữ liệu (`src/audit.py`), rồi mới thử phương án kết hợp.

Chưa làm: dò siêu tham số, hiệu chỉnh độ tin cậy, chọn ngưỡng, thử model có trọng số huấn luyện trước, viết mã Java.

## 3. Kết quả đo

Chọn model (cross-validation, cách nói model chưa từng thấy):

| Model | Macro-F1 |
|---|---|
| **Linear SVM, TF-IDF từ + ký tự** | **0,803** |
| Logistic Regression, ký tự | 0,771 |
| CNN ký tự | 0,764 |
| Logistic Regression, từ | 0,743 |
| BiGRU ký tự | 0,740 |
| fastText | 0,730 |
| Naive Bayes | 0,691 |

Tỉ lệ chọn đúng đường xử lý:

| Tập kiểm thử | Regex | SVM | Regex trước, SVM sau |
|---|---|---|---|
| 160 câu khoá trước | 55,6% | **97,5%** | 91,9% |
| 36 câu khó của audit | 83,3% | **100%** | 88,9% |
| 194 câu trong unit test của repo | **100%** | 90,2% | 95,4% |

SVM có 71.132 trọng số, file 0,92 MB, train 0,24 giây, đoán khoảng 0,7 ms mỗi câu trên CPU (bản Python).

## 4. Tin các số này đến đâu

- **97,5% là lạc quan.** Tập khoá trước và dữ liệu train cùng một nguồn soạn. Tập này cũng thiếu câu chào đơn giản mà regex vốn làm đúng, nên bất lợi cho regex.
- **100% của regex trên unit test cũng là lạc quan**, vì regex được chỉnh cho đến khi qua hết các test đó.
- **36 câu audit và 194 câu unit test không hoàn toàn "mù"**: tôi đã đọc chúng trước khi viết mẫu train, dù câu gần giống đã bị lọc khỏi tập train.
- **Phương án kết hợp được nghĩ ra sau khi xem kết quả kiểm thử**, nên cần xác nhận trên câu mới.
- Ước lượng thận trọng cho SVM là 80–90%.

## 5. Đề xuất và lý do

| Đề xuất | Suy ra từ đâu |
|---|---|
| Dùng SVM, chưa cần deep learning | Thắng cả ba mạng nơ-ron ở cross-validation, nhỏ và dễ viết lại bằng Java |
| Không thay hẳn regex | SVM làm sai 19 câu unit test mà regex đang đúng |
| Regex trước, model khi không luật nào khớp | Giảm 19 lỗi đó còn 9, và không làm hỏng câu nào regex đang đúng ở hai tập kia |
| Khi model không chắc thì về hỏi đáp như cũ | Cả 9 lỗi còn lại trên unit test là câu vốn đúng khi về mặc định nhưng bị model kéo đi. Chưa đo, ngưỡng chưa chọn |
| Thu câu người thật trước khi tối ưu thêm | Ba tập kiểm thử cho ba kết luận khác nhau về việc bên nào thắng |

Phương án kết hợp có giá: trên tập khoá trước nó thấp hơn SVM thuần 5,6 điểm, vì vài luật regex khớp quá rộng. Ví dụ "who are you?" và "bạn tên gì vậy" bị coi là hỏi về dự án trước khi model được hỏi.

## 6. Nhờ bạn kiểm tra

1. **Viết câu kiểm thử vào [`data/human_test.txt`](data/human_test.txt) trước khi đọc `src/templates.py`, `data/train.csv` và `data/challenge.txt`.** Sau khi đọc thì câu bạn viết không còn độc lập.
2. Soát nhãn: lấy ngẫu nhiên khoảng 100 dòng trong `data/train.csv`, xem có nhãn nào bạn không đồng ý.
3. Bốn nhãn có đủ không? Câu nhờ sửa dữ liệu ("xoá task này giúp tôi") hiện chưa được xếp vào đâu.
4. Trả lời sẵn cho câu ngoài lề có đáng không, khi một câu hỏi dự án bị nhận nhầm sẽ bị từ chối oan?

## 7. Hướng nâng cấp có thể xét

Chưa hướng nào được đo. Xếp theo thứ tự tôi sẽ thử:

1. **Ngưỡng độ chắc chắn.** Rẻ nhất, nhắm thẳng vào 9 lỗi còn lại. Chọn ngưỡng trên cross-validation.
2. **Thêm cặp câu bẫy tiếng Anh** dạng đã xảy ra: "has been split into", "did … split". Đây là nhóm lỗi lớn của SVM.
3. **Thu hẹp vài luật hỏi đáp của regex** để câu hỏi về trợ lý và câu "cần làm những gì" tới được model.
4. **Embedding huấn luyện trước** (multilingual-e5-small hoặc PhoBERT). Có khả năng giúp nhãn ngoài lề nhiều nhất vì hiểu nghĩa từ. Đổi lại phải tải vài trăm MB và cần ONNX Runtime trong service `ai`.
5. **Dùng ngữ cảnh** cho câu nối tiếp như "thế còn Minh Anh?".

Khi thử, xin giữ ba quy tắc: chọn phương án bằng `src/crossval.py`, không sửa `data/challenge.txt`, và chỉ chấm `human_test.txt` khi đã chốt. 160 câu khoá trước đã được xem kết quả một lần, nên tối ưu theo nó sẽ làm số đẹp lên mà không thật.

## 8. Tích hợp

Điểm gọi là `ChatIntentClassifier.classify(message)` trong [`ChatStreamService`](../../backend/ai-impl/src/main/java/io/devflow/ai/internal/ChatStreamService.java). Kế hoạch là viết phần suy luận bằng Java thuần (tách n-gram, TF-IDF, nhân ma trận), nạp trọng số từ file tài nguyên, có cờ bật tắt, và kiểm tra Java với Python cho cùng kết quả.

Hai điểm cần lưu ý:
- `develop` vừa thêm chat theo từng task (`contextTaskId`). Ở đó mọi câu không phải `GREETING` đi thẳng vào trợ lý của task, nên câu bị nhận nhầm thành chào hỏi sẽ mất câu trả lời.
- Unit test hiện có của `ChatIntentClassifier` phải tiếp tục qua. Việc này đổi hành vi nên cần một OpenSpec change.

## 9. Chạy lại

Cần `uv` và JDK 21 trở lên. Lần đầu tải thư viện Python, gồm PyTorch bản CPU.

```bash
cd ml/chat-intent
JAVA_HOME=/đường/dẫn/jdk21 ./run.sh        # khoảng 4 phút, làm lại toàn bộ
.venv/bin/python src/predict.py "sprint này toang chưa"
```

Để chấm thêm câu người thật, điền `data/human_test.txt` rồi chạy lại `run.sh`; cột "human" tự xuất hiện. Hình và ma trận nhầm lẫn nằm trong `results/`.

| File | Nội dung |
|---|---|
| `src/templates.py`, `src/build_dataset.py` | Mẫu câu và bước sinh dữ liệu |
| `src/models.py`, `src/crossval.py` | 7 model và bước chọn model |
| `src/evaluate.py`, `src/hybrid.py`, `src/audit.py` | Chấm kiểm thử, phương án kết hợp, kiểm tra rò rỉ |
| `src/Regex*.java`, `src/instrument.py` | Chạy regex thật của DevFlow để so sánh |
| `src/train.py`, `src/predict.py` | Train, lưu model và gõ câu thử |

`results/*.regex_before.out` là kết quả của regex trước commit `4512f82a`, đã lưu sẵn và không được `run.sh` tạo lại.
