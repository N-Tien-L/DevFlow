const tip=document.querySelector('#tip')
let target
function hide(){
 target?.removeAttribute('aria-describedby')
 target=null
 tip.hidden=true
}
function explain(el,title,text,color){
 function show(e){
  hide()
  target=el
  el.setAttribute('aria-describedby','tip')
  tip.innerHTML='<strong>'+title+'</strong>'+text
  tip.style.setProperty('--c',color)
  tip.hidden=false
  const rect=el.getBoundingClientRect()
  const x=e.clientX||rect.left+rect.width/2,y=e.clientY||rect.top+rect.height/2
  const left=Math.min(innerWidth-tip.offsetWidth-10,x+16)
  const top=y+tip.offsetHeight+24>innerHeight?y-tip.offsetHeight-16:y+16
  tip.style.left=Math.max(8,left)+'px'
  tip.style.top=Math.max(8,top)+'px'
 }
 el.onpointerenter=e=>{if(e.pointerType==='mouse')show(e)}
 el.onpointerleave=e=>{if(e.pointerType==='mouse'&&target===el)hide()}
 el.onclick=show
 el.onfocus=e=>{if(el.matches(':focus-visible'))show(e)}
 el.onblur=()=>{if(target===el)hide()}
 el.onkeydown=e=>{if(e.key==='Enter'||e.key===' '){e.preventDefault();show(e)}}
}
