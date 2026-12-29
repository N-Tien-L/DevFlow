for(const cell of document.querySelectorAll('td')){
 if(['Chủ trì','Phụ trách'].includes(cell.textContent))cell.className='lead'
}
function sequence(id,steps){
 const row=document.getElementById(id)
 const color=getComputedStyle(row).getPropertyValue('--c')
 function add(type,html,title,body){
  const el=document.createElement('div')
  el.className=type
  el.innerHTML=html
  el.tabIndex=0
  el.setAttribute('role','button')
  el.setAttribute('aria-label',title)
  row.append(el)
  explain(el,title,body,color)
 }
 steps.forEach(([name,text,transition,count],i)=>{
  add('step',name+(count===undefined?'':'<small>'+count+' thẻ</small>'),name,text)
  if(transition)add('link','<span></span>',name+' → '+steps[i+1][0],transition)
 })
}
sequence('cycle',[
 ['Yêu cầu','Xác định người sử dụng, vấn đề cần giải quyết và tiêu chí hoàn thành.','Dựa trên yêu cầu để xác định các phần của hệ thống cần thay đổi.'],
 ['Thiết kế','Thống nhất hành vi, cấu trúc dữ liệu và cách các module giao tiếp.','Xác định dữ liệu nào cần lưu và các ràng buộc cần bảo đảm.'],
 ['Cơ sở dữ liệu','Quản lý bảng và thay đổi cấu trúc dữ liệu thuộc phạm vi module.','Ánh xạ dữ liệu vào các thao tác nghiệp vụ.'],
 ['Backend','Thực hiện nghiệp vụ, kiểm tra quyền và cung cấp API.','Thống nhất dữ liệu trả về, lỗi và cách hiển thị.'],
 ['Frontend','Xây dựng giao diện và xử lý thao tác của người dùng.','Đối chiếu luồng thực tế với tiêu chí ban đầu.'],
 ['Kiểm thử','Chạy kiểm thử, rà soát thay đổi và khắc phục lỗi.','Xác nhận kết quả đáp ứng yêu cầu đã thống nhất.'],
 ['Bàn giao','Tích hợp thay đổi và cập nhật tài liệu, trạng thái thẻ.']
])
sequence('read',[
 ['Module cần đọc','Module này chỉ cần thông tin từ miền khác.','Gọi phương thức đọc được khai báo trong hợp đồng công khai.'],
 ['API công khai','Interface và DTO xác định dữ liệu có thể đọc.','Module sở hữu thực hiện truy vấn và trả dữ liệu theo hợp đồng.'],
 ['Module sở hữu dữ liệu','Module quản lý dữ liệu vẫn chịu trách nhiệm kiểm soát việc truy cập.']
])
sequence('event',[
 ['Module phát','Module ghi nhận một thay đổi trong nghiệp vụ của mình.','Đóng gói thông tin cần chia sẻ theo hợp đồng sự kiện.'],
 ['Sự kiện nghiệp vụ','Sự kiện mô tả điều đã xảy ra để các bên quan tâm có thể phản hồi.','Bên đăng ký nhận sự kiện và xử lý theo trách nhiệm của mình.'],
 ['Module nhận','Module nhận tự quyết định hành động tiếp theo mà không truy cập mã nội bộ của bên phát.']
])
sequence('trello',[
 ['Backlog','Công việc đang chờ ưu tiên. Đã loại thẻ mẫu khỏi tổng số.','Chọn việc cho sprint và thống nhất đầu ra.',9],
 ['To Do','Thẻ đã sẵn sàng để bắt đầu.','Người phụ trách bắt đầu thực hiện.',0],
 ['In Progress','Thành viên đang triển khai công việc.','Chuyển sang rà soát khi đã có kết quả và bằng chứng kiểm thử.',1],
 ['In Review','Nhóm đối chiếu thay đổi với tiêu chí. Nếu cần sửa, thẻ quay lại In Progress.','Xác nhận kết quả đã tích hợp và đáp ứng yêu cầu.',0],
 ['Done','Nhóm đã ghi nhận thẻ hoàn thành.',null,97]
])
window.addEventListener('scroll',()=>{if(!target?.matches(':hover'))hide()})
window.addEventListener('resize',hide)
document.addEventListener('keydown',e=>{if(e.key==='Escape')hide()})
document.addEventListener('click',e=>{if(!e.target.closest('[role=button]'))hide()})
