import { demoControls } from "@/product/demo-mode";
import {useState,useRef,useLayoutEffect,type ReactNode} from "react";
import {ArrowRightLeft, UserCheck, Users} from "lucide-react";
import {useGallery} from "@/gallery";
import {Button} from "@/components/ui/button";
import {suggestions} from "./suggestions";
import {teamMembers} from "./shared";
import {failureLabel, initialFailure, type Failure} from "./failure";

const name=(id:string)=>teamMembers.find(m=>m.initials===id)?.name ?? "—";
const field="min-h-10 max-w-full rounded-lg border bg-background px-2 text-sm";
function OwnerDialog({title, close, children}:{title:string;close:()=>void;children:ReactNode}){
  const ref=useRef<HTMLDialogElement>(null);
  useLayoutEffect(()=>{
    const dialog=ref.current!;
    dialog.showModal();
    return ()=>dialog.close();
  },[]);
  return <dialog ref={ref} aria-label={title} onCancel={close} onKeyDown={event=>{
      if(event.key==="Escape"){ event.preventDefault(); event.stopPropagation(); close(); }
    }}
    className="fixed inset-0 m-auto w-[min(26rem,92vw)] max-h-[85dvh] rounded-xl border bg-card p-5 text-sm text-card-foreground shadow-xl backdrop:bg-black/50">
    <h4 className="mb-4 text-base font-semibold">{title}</h4>
    {children}
  </dialog>;
}

export function FailureOwner(){
  const {failure:f,setFailure,t,notify,reviewTask:task,tasks,lang,product,settings,setSettings,reviewKey}=useGallery();
  const [mode,setMode]=useState<"help"|"transfer"|null>(null);
  const [target,setTarget]=useState("");
  const mine=f.actor===f.owner;
  const recipient=f.transfer===f.actor;
  const actor=name(f.actor);
  const id="CI #"+(882+(product ? f.attempts : 0));
  const reset=(source:string)=>{
    setMode(null);
    const owner=tasks.find(item=>item.id==="T-201")?.owner;
    setFailure(initialFailure(source,owner || ""));
  };
  function change(patch:Partial<Failure>,vi:string,en:string){
    const time=new Date().toLocaleTimeString("en-GB",{hour:"2-digit",minute:"2-digit"});
    if(product && patch.phase==="checking"){
      const ci=882+f.attempts;
      const keys=suggestions(t).map((_,i)=>reviewKey+"suggest"+i);
      const fix={ci,actor,submitted:time,analyzed:settings[reviewKey+"review:"+ci]==="ready",
        decisions:keys.map(key=>settings[key] || "")};
      patch.fixes=[fix,...(f.fixes ?? [])];
      // Accepted items belong to the task. Draft and skipped choices belong to the failed run.
      setSettings(previous=>{
        const next={...previous};
        for(const key of keys) if(next[key]!=="accept") delete next[key];
        return next;
      });
    }
    setFailure({...f,...patch,history:[{time,vi,en},...f.history]});
    const prefix=task.id+" · "+id+" · ";
    notify(prefix+vi,prefix+en,false,"ci",task.id);
    setMode(null);
  }
  const options=teamMembers.map(m=><option key={m.initials} value={m.initials}>{m.name}</option>);
  const open=(next:"help"|"transfer")=>{setMode(next);setTarget("")};
  const start=()=>change({owner:f.actor,phase:"active",transfer:"",helper:f.helper===f.actor?"":f.helper},
    actor+" đã nhận xử lý",actor+" took ownership");
  const [historyOpen,setHistoryOpen]=useState(false);
  const historyList=<ol className="max-h-48 overflow-auto text-xs">{f.history.map((event,i)=><li className="border-t py-2" key={i}>{event.time} · {event[lang]}</li>)}</ol>;
  const form=<div className="grid gap-2 rounded-lg bg-muted p-3">
      <label className="grid gap-1">{t("Chọn thành viên","Select member")}
        <select className={field} value={target} onChange={e=>setTarget(e.target.value)}>
          <option value="">—</option>{options.filter(o=>o.key!==f.owner)}
        </select>
      </label>
      <div className="flex flex-wrap gap-2">
        <Button disabled={!target} onClick={()=>mode==="help"?
          change({helper:target},actor+" nhờ "+name(target)+" hỗ trợ",actor+" requested help from "+name(target)):
          change({transfer:target},actor+" đề nghị chuyển cho "+name(target),actor+" requested handoff to "+name(target))}>
          {mode==="help"?t("Gửi yêu cầu","Send request"):t("Đề nghị chuyển giao","Request handoff")}
        </Button>
        <Button variant="outline" onClick={()=>setMode(null)}>{t("Huỷ","Cancel")}</Button>
      </div>
    </div>;
  return <section data-ownership className="flex min-w-0 flex-col justify-between gap-3 rounded-xl border bg-card p-4 text-sm">
    <div className="flex flex-wrap items-center justify-between gap-2">
      <h3 className="flex items-center gap-2 font-bold"><UserCheck size={17}/>{t("Phụ trách xử lý","Failure owner")}</h3>
      <span role="status" className="rounded-md bg-muted px-2 py-1 text-xs font-semibold">{failureLabel(f,t)}</span>
    </div>
    <div className="flex flex-wrap items-center gap-3">
      {f.owner && <span className="grid size-10 place-items-center rounded-full bg-accent font-bold text-accent-foreground">{f.owner}</span>}
      <div><strong>{f.owner?name(f.owner):t("Hàng đợi của nhóm","Team queue")}</strong>
      <p className="text-xs text-muted-foreground">{f.phase==="pending" ?
        (f.source==="pr"?t("Tác giả PR #142","PR #142 author"):f.source==="commit"?t("Tác giả commit 8c4a1de","Commit 8c4a1de author"):f.owner?t("Phụ trách task","Task assignee"):t("Chưa xác định được người phù hợp","No eligible match")) :
        t("Tác giả PR","PR author")+" · "+(f.source==="pr"?"Xuan Le":t("Chưa xác định","Unknown"))}</p></div>
      {product && f.history.length>0 && <Button size="sm" variant="ghost" className="ml-auto text-xs" onClick={()=>setHistoryOpen(true)}>
        {t("Lịch sử xử lý","History")} ({f.history.length})
      </Button>}
    </div>
    {product && historyOpen && <OwnerDialog title={t("Lịch sử xử lý","History")} close={()=>setHistoryOpen(false)}>
      {historyList}
      <Button className="mt-4" variant="outline" onClick={()=>setHistoryOpen(false)}>{t("Đóng","Close")}</Button>
    </OwnerDialog>}
    {!product && f.helper && <p>{t("Đã nhờ hỗ trợ","Help requested from")} · {name(f.helper)}</p>}
    {!product && f.transfer && <p className="rounded-lg bg-muted p-3">{t("Chờ ","Waiting for ")}{name(f.transfer)}{t(" xác nhận. "," to accept. ")}{name(f.owner)}{t(" vẫn phụ trách."," remains responsible.")}</p>}
    {!product && f.phase!=="resolved" && <label className="flex flex-wrap items-center justify-between gap-2 text-xs text-muted-foreground">
      {t("Thao tác với vai trò","Act as")}
      <select className={field+" text-foreground"} value={f.actor} onChange={e=>{setMode(null);setFailure({...f,actor:e.target.value})}}>{options}</select>
    </label>}
    {product && f.phase!=="resolved" && <p role="status" className="min-h-8 text-xs text-muted-foreground @min-[29rem]:min-h-4">
      {f.transfer ? <>{t("Chờ ","Waiting for ")}{name(f.transfer)}{t(" xác nhận. "," to accept. ")}{name(f.owner)}{t(" vẫn phụ trách."," remains responsible.")}</> :
        f.helper ? <>{t("Đã nhờ hỗ trợ","Help requested from")} · {name(f.helper)}</> :
        <>{t("Người thao tác CI","CI actor")} · {actor}</>}
    </p>}
    {product && mode && mine && !f.transfer && (f.phase==="pending" || f.phase==="active") &&
      <OwnerDialog title={mode==="help"?t("Yêu cầu hỗ trợ","Request help"):t("Chuyển giao","Handoff")} close={()=>setMode(null)}>
        {form}
      </OwnerDialog>}
    {!product && mode ? form : <div className={product ? "flex min-h-[4.5rem] flex-wrap content-start gap-2 @min-[29rem]:min-h-8" : "flex flex-wrap gap-2"}>
      {recipient && <>
        <Button onClick={start}>{t("Đồng ý nhận","Accept handoff")}</Button>
        <Button variant="outline" onClick={()=>change({transfer:""},actor+" từ chối nhận",actor+" declined handoff")}>{t("Từ chối","Decline")}</Button>
      </>}
      {mine && f.transfer && <Button variant="outline" onClick={()=>change({transfer:""},actor+" huỷ chuyển giao",actor+" cancelled handoff")}>{t("Huỷ chuyển giao","Cancel handoff")}</Button>}
      {!f.transfer && f.phase==="pending" && (mine||!f.owner) && <Button onClick={start}>{t("Nhận xử lý","Take ownership")}</Button>}
      {mine && !f.transfer && f.phase==="active" && <Button onClick={()=>change({phase:"checking",attempts:f.attempts+1},actor+" gửi bản sửa, chờ CI",actor+" submitted a fix for CI")}>{t("Chờ CI xác nhận","Await CI")}</Button>}
      {mine && !f.transfer && (f.phase==="pending"||f.phase==="active") && <>
        <Button variant="outline" onClick={()=>open("transfer")}><ArrowRightLeft/>{t("Chuyển giao","Handoff")}</Button>
        {!f.helper && <Button variant="outline" onClick={()=>open("help")}><Users/>{t("Yêu cầu hỗ trợ","Request help")}</Button>}
      </>}
      {!product && f.phase==="checking" && <>
        <p className="w-full">{t("Mô phỏng kiểm thử lại","Simulate retest")} · board-sync.test.ts · #{882+f.attempts}</p>
        <Button onClick={()=>change({phase:"resolved"},"CI #"+(882+f.attempts)+" đạt, đã giải quyết","CI #"+(882+f.attempts)+" passed, resolved")}>{t("CI đạt","CI passed")}</Button>
        <Button variant="outline" onClick={()=>change({phase:"active"},"CI #"+(882+f.attempts)+" thất bại, tiếp tục sửa","CI #"+(882+f.attempts)+" failed, continue fixing")}>{t("CI thất bại","CI failed")}</Button>
      </>}
      {product && demoControls && f.phase==="checking" && <p className="w-full text-muted-foreground">
        {t("Đổi kết quả kiểm thử trong menu Demo.","Set the retest result in the Demo menu.")} · CI #{882+f.attempts}
      </p>}
      {!mine && f.owner && !recipient && f.phase!=="resolved" && (!product || demoControls) && <p className="text-xs text-muted-foreground">
        {product
          ? t("Chọn "+name(f.owner)+" làm người thao tác CI trong menu Demo để điều phối.","Select "+name(f.owner)+" as the CI actor in the Demo menu to manage this failure.")
          : <>{t("Đổi vai trò sang ","Switch to ")}{name(f.owner)}{t(" để điều phối."," to manage this failure.")}</>}
      </p>}
      {f.phase==="resolved" && <p className="text-(--success)">{t("Đã kiểm thử lại thành công","Retest passed")} · CI #{882+f.attempts}</p>}
    </div>}
    {!product && f.history.length>0 && <details>
      <summary className="cursor-pointer py-1 font-semibold">{t("Lịch sử xử lý","History")} ({f.history.length})</summary>
      <ol className="max-h-48 overflow-auto text-xs">{f.history.map((event,i)=><li className="border-t py-2" key={i}>{event.time} · {event[lang]}</li>)}</ol>
    </details>}
    {!product && <div className="flex flex-wrap items-center justify-between gap-2 border-t pt-3">
      {!f.history.length ? <label className="flex flex-wrap items-center gap-2 text-xs">{t("Nguồn phân công","Routing source")}
        <select className={field} value={f.source} onChange={e=>reset(e.target.value)}>
          <option value="pr">{t("Tác giả PR","PR author")}</option>
          <option value="commit">{t("Chỉ có commit","Commit only")}</option>
          <option value="task">{t("Chỉ có task","Task only")}</option>
          <option value="none">{t("Không có ai phù hợp","No eligible match")}</option>
        </select></label> :
        <Button variant="ghost" size="sm" onClick={()=>reset("pr")}>{t("Thử lại tình huống","Restart scenario")}</Button>}
      <span className="text-xs text-muted-foreground">{t("Mô phỏng","Simulation")}</span>
    </div>}
  </section>
}
