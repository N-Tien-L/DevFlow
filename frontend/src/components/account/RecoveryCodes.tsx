import { useEffect, useRef } from 'react';
import { SecondaryButton } from '../auth/FormControls';

export function RecoveryCodes({ codes, onDone }: { codes: readonly string[]; onDone: () => void }) {
  const heading = useRef<HTMLHeadingElement>(null);
  useEffect(() => { heading.current?.focus(); }, []);

  return (
    <div className="space-y-3">
      <h3 ref={heading} tabIndex={-1} className="font-semibold text-[var(--df-ink)]">Mã khôi phục</h3>
      <p className="text-sm text-[var(--df-ink-muted)]">
        Lưu các mã này ở nơi an toàn. Mỗi mã chỉ sử dụng được một lần và chỉ hiển thị tại đây.
      </p>
      <ul className="grid gap-2 rounded-lg border border-[var(--df-border)] p-3 sm:grid-cols-2">
        {codes.map((code) => <li key={code}><code className="break-all text-sm">{code}</code></li>)}
      </ul>
      <SecondaryButton type="button" onClick={onDone}>Tôi đã lưu mã</SecondaryButton>
    </div>
  );
}
