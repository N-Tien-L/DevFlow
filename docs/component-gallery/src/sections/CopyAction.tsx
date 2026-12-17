import { useState } from "react";
import { Copy, Check } from "lucide-react";
import { Button } from "@/components/ui/button";
import { useGallery } from "@/gallery";

export function CopyAction({label, value}: {label:string; value:string}) {
  const {t}=useGallery();
  const [result,setResult]=useState<"copied"|"blocked"|"pending">();
  async function copy(){
    setResult("pending");
    try {
      await navigator.clipboard.writeText(value);
      setResult("copied");
    } catch {
      setResult("blocked");
    }
  }
  return <div className="grid min-w-0 gap-1">
    <Button variant="outline" disabled={result==="pending"} onClick={copy}
      className="h-auto min-h-10 max-w-full justify-self-start whitespace-normal">
      {result==="copied"?<Check/>:<Copy/>}{label}
    </Button>
    <span role="status" className="text-xs text-muted-foreground empty:hidden">
      {result==="copied"?t("Đã sao chép","Copied"):result==="blocked"?t("Trình duyệt chặn sao chép. Chọn văn bản bên dưới để sao chép thủ công.","Clipboard blocked. Select the text below to copy manually."):null}
    </span>
    {result==="blocked" && <textarea aria-label={label} readOnly rows={4} value={value}
      onFocus={e=>e.currentTarget.select()} className="w-full min-w-0 rounded-md border bg-background p-2 font-mono text-xs"/>}
  </div>
}
