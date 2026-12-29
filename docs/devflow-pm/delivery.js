function strip(id,steps){
 const container=root(id)
 function attach(el,name,info){
  container.append(el)
  explain(el,name,info,getComputedStyle(container).getPropertyValue('--c').trim())
 }
 steps.forEach(([name,info,transition],i)=>{
  const node=document.createElement('button')
  node.textContent=name
  attach(node,name,info)
  if(i===steps.length-1)return
  const link=document.createElement('div')
  link.tabIndex=0
  link.setAttribute('role','button')
  const title=name+' → '+steps[i+1][0]
  link.setAttribute('aria-label',title)
  link.innerHTML='<i></i>'
  attach(link,title,transition)
 })
}
function chain(id,steps){
 diagram(id,steps.map(([name,info,transition,cls,sub])=>[[name,info,cls,sub]]),steps.slice(0,-1).map((step,i)=>[i,i+1,step[2]]))
}
function branches(id,first,second,items,last){
 const rows=[[first],[second],items.map(([name,sub,info])=>[name,info,'',sub])]
 const links=[[0,1,second[1]]]
 if(last)rows.push([last])
 items.forEach((item,i)=>{
  links.push([1,i+2,item[3],'split'])
  if(last)links.push([i+2,items.length+2,item[4],'join'])
 })
 diagram(id,rows,links)
}
