const mobile=matchMedia('(max-width:760px)')
const root=id=>document.getElementById(id)
const violet='#be9bff',green='#62e5bf',orange='#ffba76',blue='#78beff'
function draw(id,render){
 const container=root(id)
 const svg=document.createElementNS('http://www.w3.org/2000/svg','svg')
 container.prepend(svg)
 function repaint(){
  const notes=[]
  function group(color,title,info,markup){
   notes.push([title,info,color])
   return `<g tabindex="0" role="button" style="color:${color}" aria-label="${title}">${markup}</g>`
  }
  function edge(d,color,title,info,options={}){
   const {arrow=true,label='',x,y,dash=false}=options
   const end=id+notes.length
   return group(color,title,info,`
    <defs><marker id="${end}" markerWidth="10" markerHeight="10" markerUnits="userSpaceOnUse" refX="9" refY="5" orient="auto"><path fill="currentColor" d="M0 0L10 5L0 10Z"/></marker></defs>
    <path d="${d}" class="track" stroke-dasharray="${dash?'6 5':'none'}" marker-end="${arrow?'url(#'+end+')':'none'}"/>
    <path class="hit" d="${d}"/>
    <circle class="moving" r="3"><animateMotion path="${d}" dur="${dash?6:id==='git'?5:2.6}s" begin="-${notes.length*.53}s" repeatCount="indefinite"/></circle>
    ${label?`<text x="${x}" y="${y}" class="annotation">${label}</text>`:''}`)
  }
  svg.innerHTML=render(container.clientWidth,edge,group)
  svg.querySelectorAll('g').forEach((g,i)=>explain(g,...notes[i]))
 }
 new ResizeObserver(repaint).observe(container)
 mobile.addEventListener('change',repaint)
}
function diagram(id,rows,links){
 const container=root(id)
 const nodes=[]
 for(const row of rows){
  const holder=row.length===1?container:document.createElement('div')
  if(holder!==container){holder.className='row';container.append(holder)}
  for(const item of row){
   const [name,desc,cls='',sub='']=item
   const button=document.createElement('button')
   button.className=cls
   button.innerHTML=name+(sub?'<small>'+sub+'</small>':'')
   holder.append(button)
   nodes.push({name,button})
   explain(button,name,desc,getComputedStyle(button).borderTopColor)
  }
 }
 draw(id,(w,edge)=>{
  const pts=nodes.map(({button:n})=>({x:n.offsetLeft+n.offsetWidth/2,y:n.offsetTop+n.offsetHeight/2,l:n.offsetLeft,r:n.offsetLeft+n.offsetWidth,t:n.offsetTop,b:n.offsetTop+n.offsetHeight}))
  return links.map(([from,to,desc,mode],i)=>{
   const a=pts[from],b=pts[to],mid=(b.t+a.b)/2
   let d=`M${a.x} ${a.b}C${a.x} ${mid} ${b.x} ${mid} ${b.x} ${b.t-4}`
   let options={},c=getComputedStyle(container).getPropertyValue('--c').trim()
   if(mode==='inline'){
    const x=w*.04
    d=`M${a.l} ${a.y}H${x+10}Q${x} ${a.y} ${x} ${a.y+10}V${b.y-10}Q${x} ${b.y} ${x+10} ${b.y}H${b.l-4}`
    c=violet
    options={label:mobile.matches?'Tự làm':'Tự thực hiện',x:mobile.matches?27:(a.l+x)/2,y:a.y-12,dash:true}
   }else if(mode==='retry'){
    const x=w*.967
    d=`M${a.r} ${a.y}H${x-12}Q${x} ${a.y} ${x} ${a.y-12}V${b.y+12}Q${x} ${b.y} ${x-12} ${b.y}H${b.r+4}`
    c='#ff9987'
    options={label:'Không',x:mobile.matches?w-24:(a.r+x)/2,y:a.y-11,dash:true}
   }else if(mode==='pass'){
    c=green
    options={label:'Có',x:a.x+23,y:mid+5}
   }else if(mobile.matches&&mode==='split'&&to>2){
    const x=12+7*(to-3)
    d=`M${a.x} ${a.b}V${a.b+13}H${x}V${b.y}H${b.l-4}`
   }else if(mobile.matches&&mode==='join'&&from<to-1){
    const x=w-12-7*(to-from-2)
    d=`M${a.r} ${a.y}H${x}V${b.t-14}H${b.x}V${b.t-4}`
   }
   return edge(d,c,nodes[from].name+' → '+nodes[to].name,desc,options)
  }).join('')
 })
}
window.addEventListener('scroll',()=>{if(!target?.matches(':hover'))hide()})
window.addEventListener('resize',hide)
document.addEventListener('keydown',e=>{if(e.key==='Escape')hide()})
document.addEventListener('click',e=>{if(!e.target.closest('button,g,[role=button]'))hide()})
