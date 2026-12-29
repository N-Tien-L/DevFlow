const number=document.querySelector('main').dataset.card
const narrow=matchMedia('(max-width:760px)')
const colors=['var(--theme)','#6de1cd','#c3a6ff']
graphs.forEach(([tab,title,groups,links],index)=>{
 const section=document.createElement('section')
 section.id='part-'+(index+1)
 section.style.setProperty('--c',colors[index])
 document.querySelector('nav').insertAdjacentHTML('beforeend',`<a href="#${section.id}">0${index+1} &nbsp; ${tab}</a>`)
 section.innerHTML=`<h2><b>${number}.${index+1}</b>${title}</h2><div class="map flow"><svg></svg></div>`
 document.querySelector('#diagrams').append(section)
 const map=section.querySelector('.flow'), svg=map.querySelector('svg')
 const nodes=[]
 for(const group of groups){
  const layer=document.createElement('div')
  layer.className='layer'
  map.append(layer)
  for(const raw of group){
   const [name,summary,info]=raw.split('|')
   const el=document.createElement('button')
   el.innerHTML=`<span class="title"><i></i>${name}</span><small>${summary}</small>`
   layer.append(el)
   nodes.push({el,name})
   explain(el,name,info,getComputedStyle(section).getPropertyValue('--c'))
  }
 }
 function layout(){
  const color=getComputedStyle(section).getPropertyValue('--c')
  const points=nodes.map(({el})=>({l:el.offsetLeft,r:el.offsetLeft+el.offsetWidth,t:el.offsetTop,b:el.offsetTop+el.offsetHeight,x:el.offsetLeft+el.offsetWidth/2,y:el.offsetTop+el.offsetHeight/2}))
  const marker='arrow'+index
  svg.innerHTML=`<defs><marker id="${marker}" markerWidth="6" markerHeight="6" refX="5" refY="3" orient="auto"><path fill="${color}" d="M0 0L6 3L0 6Z"/></marker></defs>`+links.map(([from,to,info,caption],i)=>{
   const a=points[from],b=points[to]
   let d,tx,ty
   if(narrow.matches){
    if(to===from+1){
     d=`M${a.x} ${a.b}V${b.t-5}`
     tx=a.x+18;ty=(a.b+b.t)/2+3
    }else{
     const fan=nodes[to].el.parentNode.children.length===5
     const right=fan ? to%2===0 : nodes[from].el.parentNode.children.length>1 && (nodes[to].el.parentNode.children.length===1||from%2===1)
     const x=right?a.r:a.l,sign=right?1:-1
     const parallel=nodes[from].el.parentNode.children.length===3 && nodes[to].el.parentNode.children.length===3
     const gap=fan ? (to<5?14:31) : parallel ? 14+(from%3)*10 : 13+(to-from-2)*7
     const mid=x+sign*gap
     d=`M${x} ${a.y}Q${mid} ${a.y} ${mid} ${a.y+16}V${b.y-16}Q${mid} ${b.y} ${x+sign*4} ${b.y}`
     tx=mid;ty=(a.y+b.y)/2
    }
   }else{
    const x=(a.r+b.l)/2
    d=`M${a.r} ${a.y}C${x} ${a.y} ${x} ${b.y} ${b.l-5} ${b.y}`
    tx=x;ty=(a.y+b.y)/2-10
    if(caption&&a.y!==b.y){tx=x-19;ty=a.y+(b.y-a.y)*.25}
   }
   const name=nodes[from].name+' → '+nodes[to].name
   return `<g tabindex="0" role="button" aria-label="${name}"><path class="track" d="${d}" marker-end="url(#${marker})"/><circle r="3"><animateMotion path="${d}" dur="${narrow.matches?4:3}s" begin="-${i*.6}s" repeatCount="indefinite"/></circle><path class="hit" d="${d}"/>${caption?`<text class="edge-label" x="${tx}" y="${ty}">${caption}</text>`:''}</g>`
  }).join('')
  svg.querySelectorAll('g').forEach((g,i)=>explain(g,g.getAttribute('aria-label'),links[i][2],color))
 }
 new ResizeObserver(layout).observe(map)
})
