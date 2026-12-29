const nav=[...document.querySelectorAll('nav a')]
function mark(){
 hide()
 const current=innerHeight+scrollY>=document.documentElement.scrollHeight-2?nav.at(-1):nav.filter(a=>document.querySelector(a.hash).getBoundingClientRect().top<=innerHeight*.4).at(-1)||nav[0]
 nav.forEach(a=>a===current?a.setAttribute('aria-current','location'):a.removeAttribute('aria-current'))
}
mark()
window.addEventListener('scroll',mark)
window.addEventListener('resize',mark)
document.addEventListener('keydown',e=>{if(e.key==='Escape')hide()})
document.addEventListener('click',e=>{if(!e.target.closest('button,g'))hide()})
