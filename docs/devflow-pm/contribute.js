draw('git',(w,edge,group)=>{
 const left=mobile.matches?82:116,span=w-left-14
 const X=f=>left+span*f
 const rows=[
 ['main','#a3b7cb','Nhánh mặc định của kho mã nguồn. Nhóm giữ phiên bản nền ở đây.'],
 ['develop',violet,'Nhánh tích hợp. Các PR trong phạm vi đối chiếu đều nhắm vào develop.'],
 ['feature/A',blue,'Một nhánh tính năng được tạo và gộp lại sau khi thay đổi đạt yêu cầu.'],
 ['feature/B',green,'Thành viên khác có thể làm việc song song trên một nhánh riêng.'],
 ['fix/*',orange,'Nhánh sửa lỗi tách từ develop và quay lại qua PR.'],
 ['chore/*','#f397cb','Nhánh bảo trì hoặc lưu trữ đặc tả sau khi tích hợp.']]
 const Y=i=>24+i*52
 let s='',dots=''
 function point(i,t,merge=false){
  const x=X(t),y=Y(i),[name,c]=rows[i]
  dots+=group(c,merge?'Gộp vào develop':'Commit · '+name,merge?'Thay đổi từ nhánh công việc đã được tích hợp qua PR.':'Một phiên bản được ghi lại trong lịch sử Git của nhánh '+name+'.',
   (merge?`<circle class="ring" cx="${x}" cy="${y}" r="9"/>`:'')+`<circle class="dot" cx="${x}" cy="${y}" r="${merge?5:6}"/>`)
 }
 rows.forEach(([name,c,info],i)=>{
  s+=group(c,name,info,`<text x="3" y="${Y(i)+5}" style="fill:currentColor">${name}</text>`)
  if(i<2)s+=edge('M'+X(i?0.055:0)+' '+Y(i)+'H'+X(1),c,name,info)
 })
 s+=edge(`M${X(0)} 24 C${X(.04)} 24 ${X(.015)} 76 ${X(.055)} 76`,violet,'Khởi tạo develop','Nhánh tích hợp bắt đầu từ một phiên bản chung với main.',{arrow:false})
 point(0,0);point(1,.055)
 ;[[.1,.41],[.22,.61],[.48,.80],[.67,.94]].forEach(([a,b],n)=>{
  const i=n+2,y=Y(i),[name,c,info]=rows[i]
  const bend=span*.064
  s+=edge(`M${X(a)} 76 C${X(a)+bend} 76 ${X(a)} ${y} ${X(a)+bend} ${y} H${X(b)-bend} C${X(b)} ${y} ${X(b)-bend} 76 ${X(b)} 76`,c,name,info,{arrow:false})
  if(!mobile.matches||n===1)point(1,a)
  point(i,a+(b-a)*(n===0?.69:.5))
  if(span>500)point(i,a+.085)
  point(1,b,true)
 })
 return s+dots
})
diagram('workflow',[
 [['Nhận ticket Trello','Xác nhận người phụ trách, phạm vi và tiêu chí nghiệm thu.','trello']],
 [['Cập nhật origin/develop','Chạy git fetch origin để lấy trạng thái mới nhất của nhánh tích hợp.','local']],
 [['Tạo nhánh riêng','Tách nhánh công việc từ origin/develop.','local']],
 [['Đặc tả OpenSpec','Thống nhất thay đổi hành vi trước khi viết code. Việc bảo trì, tài liệu và sửa một dòng có thể bỏ qua bước này.','local']],
 [['Viết code và kiểm thử local','Triển khai từng đầu việc và chạy kiểm tra trên máy cá nhân.','local']],
 [['Commit và push','Ghi thay đổi bằng Conventional Commits và đẩy nhánh lên GitHub.','local']],
 [['Pull request','Mở hoặc cập nhật PR vào develop, liên kết ticket và ghi cách kiểm chứng.','github']],
 [['CI','GitHub Actions chạy các kiểm tra tự động phù hợp.','github'],['Code review','Người rà soát đối chiếu mã nguồn với yêu cầu và phản hồi về rủi ro.','github']],
 [['Đạt yêu cầu?','Kiểm tra kết quả CI, phản hồi review và tiêu chí nghiệm thu trước khi gộp.','github decision']],
 [['Gộp vào develop','Tích hợp phiên bản đã kiểm tra vào nhánh chung.','finish']],
 [['Lưu trữ OpenSpec','Với thay đổi có OpenSpec, cập nhật đặc tả chuẩn và lưu hồ sơ thay đổi.','finish']],
 [['Trello · Done','Đóng checklist và xác nhận kết quả bàn giao trên thẻ.','finish']]
],[
 [0,1,'Bắt đầu từ yêu cầu đã xác định trên thẻ.'],[1,2,'Dùng mốc từ remote để tránh tạo nhánh trên bản cũ.'],[2,3,'Ghi rõ phần nào sẽ thay đổi trên nhánh này.'],[3,4,'Triển khai theo đặc tả được duyệt.'],[4,5,'Khi kiểm tra local đạt, chọn các file liên quan để commit.'],[5,6,'Đưa thay đổi lên GitHub để nhóm có thể rà soát.'],[6,7,'Bản cập nhật PR kích hoạt kiểm tra tự động.'],[6,8,'Đồng đội đọc thay đổi và kiểm chứng thủ công.'],[7,9,'Xem kết quả kiểm tra trên đúng phiên bản.'],[8,9,'Đối chiếu phản hồi và các vấn đề cần xử lý.'],[9,4,'Sửa trên cùng nhánh, chạy lại kiểm thử và push để cập nhật PR.','retry'],[9,10,'Khi đáp ứng yêu cầu, gộp PR vào develop.','pass'],[10,11,'Sau khi xác nhận merge, lưu trữ thay đổi có đặc tả.'],[11,12,'Cập nhật checklist và đóng thẻ sau nghiệm thu.']
])
function fan(id,first,items,last,tail=[]){
 const links=[[0,1,first[1][1]]]
 items.forEach((item,i)=>links.push([1,i+2,item[4],'split'],[i+2,items.length+2,item[5],'join']))
 tail.forEach((item,i)=>links.push([items.length+2+i,items.length+3+i,item[1]]))
 diagram(id,[...first.map(n=>[n]),items,[last],...tail.map(n=>[n])],links)
}
fan('spec',[
 ['Ticket Trello','Nguồn yêu cầu và tiêu chí nghiệm thu.'],['OpenSpec Change','Tập hợp lý do, thiết kế, hành vi và công việc của cùng một thay đổi.']
],[
 ['proposal.md','Xác định vấn đề cần giải quyết và giới hạn phạm vi.','','Tại sao cần thay đổi?','Làm rõ mục tiêu của ticket.','Kiểm tra đề xuất có đúng nhu cầu không.'],
 ['design.md','Mô tả kiến trúc, phương án và các đánh đổi kỹ thuật.','','Làm thế nào?','Xác định giải pháp kỹ thuật.','Xem lại phụ thuộc, dữ liệu và rủi ro.'],
 ['specs/','Định nghĩa các hành vi thay đổi bằng tình huống có thể kiểm thử.','','Hệ thống phải làm gì?','Chuyển yêu cầu thành tình huống.','Kiểm tra từng hành vi và điều kiện biên.'],
 ['tasks.md','Danh sách công việc và kiểm tra cần thực hiện.','','Cần làm những việc nào?','Chia nhỏ phần triển khai.','Xác nhận các việc đủ để đáp ứng tiêu chí.']
],['Rà soát và phê duyệt','Thống nhất cả bốn phần trước khi thay đổi hành vi.'],[
 ['Triển khai và kiểm chứng','Viết code theo tasks.md, kiểm tra kết quả với các tình huống trong specs/.'],
 ['Gộp PR và lưu trữ','Sau khi gộp PR, cập nhật đặc tả và lưu hồ sơ OpenSpec.']
])
fan('trace',[
 ['Mã ticket · T-XXX','Mã nhận diện chung cho một đầu việc.'],['Liên kết công việc','Dùng mã ticket và các liên kết trong PR để đối chiếu hồ sơ của cùng một thay đổi.']
],[
 ['Trello','Lưu người phụ trách, yêu cầu và checklist.','','Yêu cầu','Tra cứu thẻ theo mã.','Xác định kết quả cần đạt.'],
 ['OpenSpec','Ghi lại thiết kế và hành vi đã thống nhất.','','Đặc tả','Tìm thư mục thay đổi theo mã ticket.','Đối chiếu hành vi đã duyệt.'],
 ['Nhánh Git','Cô lập phần việc với nhánh tích hợp.','','Phạm vi code','Tra tên nhánh gắn với ticket.','Xác định thay đổi thuộc công việc nào.'],
 ['Commit','Lưu tác giả, nội dung và phiên bản thay đổi.','','Lịch sử','Lần theo các commit trong nhánh hoặc PR.','Kiểm tra phiên bản đã triển khai.'],
 ['Pull request','Tổng hợp thay đổi, kết quả CI, review và commit tích hợp.','','Tích hợp','Tìm PR có mã ticket trong tiêu đề.','Đối chiếu phiên bản đã gộp vào develop.']
],['Truy vết yêu cầu','Xác định yêu cầu ban đầu, thay đổi trong code và bằng chứng kiểm chứng tương ứng.'])
