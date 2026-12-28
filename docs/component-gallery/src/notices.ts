export type Kind = "ci" | "mention" | "assignment" | "comment" | "deadline" | "pr" | "update";
export type Notice = {
  id:number; vi:string; en:string; read:boolean; failure?:boolean;
  kind:Kind; task?:string; actor?:string; time?:string; yesterday?:boolean;
  body?:[string,string]; archived?:boolean;
};

export const seed:Notice[] = [
  {id:8,kind:"ci",task:"T-201",time:"10:42",failure:true,read:false,
    vi:"CI #882 thất bại trên PR #142",en:"CI #882 failed on PR #142",
    body:["Sau khi STOMP kết nối lại, thẻ quay về cột Chờ làm. Kiểm tra log trước khi duyệt PR.","After STOMP reconnects, the card returns to Backlog. Check the log before reviewing the PR."]},
  {id:7,kind:"mention",task:"T-204",time:"10:36",actor:"Xuan Le",read:false,
    vi:"Xuan Le đã nhắc đến bạn",en:"Xuan Le mentioned you",
    body:["@Tien Lam Khi bấm Ctrl K trong ô bình luận, bạn muốn mở bảng lệnh hay giữ con trỏ trong ô nhập?","@Tien Lam When I press Ctrl K in a comment, should we open the command palette or keep focus in the editor?"]},
  {id:6,kind:"pr",task:"T-208",time:"10:18",actor:"Anh Ly",read:false,
    vi:"Anh Ly đã mở PR #139",en:"Anh Ly opened PR #139",
    body:["Giữ cảnh báo khi đồng bộ lại thông báo có liên kết cũ. Đã bổ sung kiểm thử cho trường hợp task bị lưu trữ.","Preserve warnings when resyncing stale links. Added coverage for archived tasks."]},
  {id:5,kind:"assignment",task:"T-198",time:"09:45",actor:"Minh Khoa",read:false,
    vi:"Minh Khoa đã giao việc cho bạn",en:"Minh Khoa assigned you a task",
    body:["Thống nhất nội dung báo lỗi khi dịch vụ AI quá tải. Kiểm tra cả giao diện tiếng Việt và tiếng Anh.","Standardize the error message when AI is overloaded. Check both Vietnamese and English."]},
  {id:4,kind:"deadline",task:"T-201",time:"09:00",read:true,
    vi:"Công việc đến hạn hôm nay",en:"Task due today",
    body:["Đối chiếu trạng thái bảng khi mất kết nối trước khi kết thúc ngày làm việc.","Verify board state after a disconnect before the end of the day."]},
  {id:3,kind:"comment",task:"T-196",time:"17:24",yesterday:true,actor:"Anh Ly",read:true,
    vi:"Anh Ly đã bình luận",en:"Anh Ly commented",
    body:["Mình đã có dữ liệu mẫu cho bảng 500 thẻ. Chạy lại phép đo sau khi cập nhật truy vấn nhé.","The 500-card board fixture is ready. Let's measure again after the query update."]},
  {id:2,kind:"mention",task:"T-181",time:"16:10",yesterday:true,actor:"Minh Khoa",read:true,
    vi:"Minh Khoa đã nhắc đến bạn",en:"Minh Khoa mentioned you",
    body:["@Tien Lam Bạn xem lại cách hiển thị điểm rủi ro với PR lớn nhé.","@Tien Lam Could you review the risk score display for large PRs?"]},
  {id:1,kind:"comment",task:"T-208",time:"14:20",yesterday:true,archived:true,read:true,
    vi:"Mở liên kết lưu trữ T-208",en:"Open archived link T-208"},
];
