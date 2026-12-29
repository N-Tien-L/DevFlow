const diagrams=[
 ['governance','Quản trị dự án từ mục tiêu đến kế hoạch','#55e4c7',[
 ['Project Charter','Thống nhất mục tiêu và mốc bàn giao','Hiến chương v2.0 ghi nhận thời hạn bảo vệ 04/01/2027. Nhóm dùng mốc này để cân đối phạm vi web, mobile và bản demo năm dịch vụ.','Xác định những đầu ra cần thiết để đạt mục tiêu chung.'],
 ['Phạm vi & WBS','Chia sản phẩm thành các gói công việc','WBS là cấu trúc phân rã công việc. Ví dụ, với bản mobile, nhóm cần tách phần giao diện, tích hợp API và kiểm thử trên thiết bị.','Khi đã biết từng đầu ra, nhóm có thể so sánh mức cần thiết của chúng.'],
 ['MoSCoW','Ưu tiên theo kỳ bàn giao','Must là phần bắt buộc, Should là phần nên có, Could là phần có thể thêm. Won’t là phần chủ động để ngoài kỳ này. Ví dụ, triển khai production tổng quát có thể để sau demo.','Với mỗi hạng mục ưu tiên, xác định ai thực hiện và ai chịu trách nhiệm cuối cùng.'],
 ['RACI','Phân định trách nhiệm của Tiên và Xuân','R thực hiện, A chịu trách nhiệm cuối cùng, C được tham vấn và I được thông báo. Với Board, Xuân giữ vai trò A/R và Tiên được tham vấn theo hiến chương.','Người phụ trách kiểm tra các phụ thuộc, giới hạn nguồn lực và rủi ro trước khi nhận việc.'],
 ['Quản lý rủi ro','Rà soát phụ thuộc và phương án dự phòng','Hai thành viên cùng thay đổi các module liên quan có thể gặp lỗi tích hợp. Nhóm thống nhất hợp đồng API và sự kiện trước khi triển khai song song.','Đưa công việc có rủi ro cao và phần cần kiểm chứng sớm vào kế hoạch phù hợp.'],
 ['Kế hoạch sprint','Chốt mục tiêu, ticket và tiêu chí hoàn thành','Mỗi sprint cần một kết quả có thể tích hợp. Ví dụ, Sprint 6 gom các thẻ T-053 đến T-058 để cải thiện việc quản lý thẻ và kết nối GitHub.']
 ]],
 ['sprint','Scrum rút gọn kết hợp Kanban trên Trello','#79bcff',[
 ['Backlog','Ưu tiên theo mục tiêu sprint','Scrum rút gọn giúp nhóm thống nhất kết quả cần đạt. Kanban thể hiện trạng thái của từng thẻ trong suốt quá trình thực hiện.','Chọn thẻ phù hợp với mục tiêu và khả năng của nhóm trong sprint này.'],
 ['To Do','Giao người phụ trách và chốt đầu ra','Ví dụ ở Sprint 6, Tiên phụ trách T-056. Người được nhắc tên trong bình luận cần nhận thông báo.','Khi người phụ trách bắt đầu làm, thẻ chuyển sang In Progress.'],
 ['In Progress','Đặc tả, lập trình và kiểm thử','Với thay đổi hành vi, nhóm lập OpenSpec, triển khai trên nhánh riêng và chạy các kiểm thử liên quan.','Mở pull request vào develop và cung cấp kết quả kiểm tra để người rà soát có thể đối chiếu.'],
 ['In Review','Kiểm tra CI và rà soát thay đổi','Đây là bước rà soát theo quy trình đề ra. Nếu chưa đạt, người thực hiện quay lại sửa và thử lại. PR đã merge chưa đủ để chứng minh có review chéo.','Khi thay đổi đã tích hợp và đạt tiêu chí nghiệm thu, cập nhật checklist và đóng thẻ.'],
 ['Done','Ghi nhận phần đã nghiệm thu','Với T-056, PR #72 chứa thay đổi và PR #77 lưu trữ đặc tả. Đếm thẻ Done cho biết số đầu việc đã đóng, chưa phản ánh tổng công sức.','Tổng hợp các thẻ đã đóng và phần còn dở để kiểm tra kết quả cả sprint.'],
 ['Rà soát hằng tuần','Đối chiếu Trello, GitHub và bản demo','Hai thành viên đối chiếu trạng thái công việc với kết quả tích hợp và ghi nhận quyết định trong biên bản tuần. Đây là hoạt động của nhóm, không phải một cột Trello.','Phản hồi và phần chưa hoàn thành trở lại backlog để nhóm cân nhắc cho sprint tiếp theo.']
 ]],
 ['scope','Điều chỉnh phạm vi và quản lý thay đổi','#c2a1ff',[
 ['Kế hoạch gốc','5 sprint cho sản phẩm web','Lộ trình ban đầu đi từ nền tảng và xác thực đến bảng Kanban, Git/CI, AI và triển khai. Đó là mốc để đối chiếu khi có yêu cầu mới.','Khi yêu cầu vượt phạm vi gốc, ghi rõ phần cần bổ sung trước khi ước lượng.'],
 ['Yêu cầu bổ sung','Mobile và kiến trúc năm dịch vụ','Ứng dụng Expo cần kiểm thử luồng người dùng trên thiết bị. T-085 bổ sung yêu cầu vận hành năm dịch vụ với năm cơ sở dữ liệu.','So sánh yêu cầu mới với những gì hệ thống đang hỗ trợ và chỉ ra các luồng bị ảnh hưởng.'],
 ['Đánh giá tác động','Xem lại phụ thuộc, thời gian và rủi ro','Ví dụ, khi tách dịch vụ, nhóm cần kiểm tra lại đăng nhập, cập nhật realtime và thông báo xuyên dịch vụ trên cả web và mobile.','Dùng kết quả đánh giá để quyết định phần phải làm, phần có thể lùi và người chịu trách nhiệm.'],
 ['Cập nhật kế hoạch','10 sprint trong 8 giai đoạn và các hạng mục bổ sung','Lộ trình mở rộng thêm năm sprint. Mobile và chuyển đổi kiến trúc là những phạm vi bổ sung cần theo dõi riêng trong kế hoạch.','Chuyển quyết định thành ticket có thể truy vết và mô tả rõ hành vi cần đạt.'],
 ['Trello & OpenSpec','Ghi yêu cầu và tiêu chí kiểm chứng','Với T-085, PR #119 khởi tạo kế hoạch. PR #150 và #151 cập nhật mục tiêu tương đương tính năng và cách triển khai.','Tách công việc lớn thành các PR nhỏ và kiểm tra từng phần trước khi thử toàn luồng.'],
 ['Tích hợp & kiểm tra','So sánh kết quả với phạm vi đã duyệt','Ở T-085, nhiều PR đã được gộp nhưng vẫn cần kiểm chứng đầy đủ các luồng. Trạng thái một PR không quyết định trạng thái của cả ticket.']
 ]]
]
for(const [id,title,color,steps] of diagrams){
 const section=document.createElement('section')
 section.id=id
 section.style.setProperty('--c',color)
 section.innerHTML=`<h2><b>1.${diagrams.findIndex(d=>d[0]===id)+1}</b>${title}</h2><div class="map"><svg></svg>${steps.map(([name,desc],i)=>`<button><span class="title"><i>0${i+1}</i>${name}</span><small>${desc}</small></button>`).join('')}</div>`
 document.querySelector('#diagrams').append(section)
 const map=section.querySelector('.map'),svg=map.querySelector('svg'),nodes=[...map.querySelectorAll('button')]
 nodes.forEach((el,i)=>explain(el,steps[i][0],steps[i][2],color))
 function layout(){
  const points=nodes.map(el=>({l:el.offsetLeft,r:el.offsetLeft+el.offsetWidth,t:el.offsetTop,b:el.offsetTop+el.offsetHeight,x:el.offsetLeft+el.offsetWidth/2,y:el.offsetTop+el.offsetHeight/2}))
  const paths=points.slice(0,steps[5][3]?6:5).map((a,i)=>{
   const b=points[(i+1)%6]
   if(i===5)return `M${a.l} ${a.y} H32 Q18 ${a.y} 18 ${a.y-14} V${b.y+14} Q18 ${b.y} 32 ${b.y} H${b.l-5}`
   if(a.x===b.x)return `M${a.x} ${a.b}V${b.t-5}`
   return a.x<b.x?`M${a.r} ${a.y}H${b.l-5}`:`M${a.l} ${a.y}H${b.r+5}`
  })
  svg.innerHTML=`<defs><marker id="arrow-${id}" markerWidth="6" markerHeight="6" refX="5" refY="3" orient="auto"><path fill="${color}" d="M0 0L6 3L0 6Z"/></marker></defs>`+paths.map((d,i)=>`<g role="button" tabindex="0" aria-label="${steps[i][0]} đến ${steps[(i+1)%6][0]}"><path class="track" d="${d}" marker-end="url(#arrow-${id})" stroke-dasharray="${i===5?'6 5':'none'}"/><circle r="3"><animateMotion path="${d}" dur="${i===5?5:2.6}s" begin="-${i*.45}s" repeatCount="indefinite"/></circle><path class="hit" d="${d}"/></g>`).join('')
  svg.querySelectorAll('g').forEach((el,i)=>explain(el,steps[i][0]+' → '+steps[(i+1)%6][0],steps[i][3],color))
 }
 new ResizeObserver(layout).observe(map)
}
