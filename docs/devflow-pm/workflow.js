const chart=document.querySelector('#chart')
const readout=document.querySelector('#readout')
const max=Math.max(...weeklyMerges.map(([,count])=>count))
let cumulative=0
weeklyMerges.forEach(([date,count],index)=>{
 cumulative+=count
 const total=cumulative
 const button=document.createElement('button')
 button.innerHTML=count+'<i></i><small>'+date+'</small>'
 button.style.setProperty('--ratio',count/max)
 button.style.setProperty('--delay',index*.035+'s')
 button.setAttribute('aria-label','Tuần '+date+', gộp '+count+' PR, lũy kế '+total+' PR')
 function select(){
  chart.querySelector('[aria-pressed=true]')?.setAttribute('aria-pressed','false')
  button.setAttribute('aria-pressed','true')
  readout.innerHTML='<strong>Tuần bắt đầu '+date+'</strong><span>Trong tuần · '+count+' PR</span><span>Lũy kế · '+total+' PR</span>'
 }
 button.onmouseenter=button.onfocus=button.onclick=select
 chart.append(button)
 if(index===weeklyMerges.length-1)select()
})
