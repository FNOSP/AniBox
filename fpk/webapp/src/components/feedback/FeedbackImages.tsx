// components/feedback/FeedbackImages.tsx —— 网页端反馈附图上传组件。
// 选图（原生 file input）→ 浏览器 canvas 压缩（prepareImage）→ 卡片预览 → 提交工单时逐张上传至私有桶。
import { useCallback, useRef, useState } from "react";
import { ImagePlus as IcoImgPlus, X as IcoX } from "@/components/icons";
import { discardPrepared, prepareImage, type PreparedImage } from "../../lib/community";

function fmtSize(n: number): string {
  if (n < 1024) return `${n} B`;
  if (n < 1024 * 1024) return `${Math.round(n / 1024)}KB`;
  return `${(n / (1024 * 1024)).toFixed(1)}MB`;
}

export const FEEDBACK_MAX_IMAGES = 6;

export function FeedbackImages({
  images,
  onChange,
}: {
  images: PreparedImage[];
  onChange: (next: PreparedImage[]) => void;
}) {
  const inputRef = useRef<HTMLInputElement | null>(null);
  const [busy, setBusy] = useState(false);
  const [err, setErr] = useState("");

  const handleFiles = useCallback(
    async (files: FileList | null) => {
      if (!files || files.length === 0 || busy) return;
      const remain = FEEDBACK_MAX_IMAGES - images.length;
      if (remain <= 0) return;
      const picked = Array.from(files).slice(0, remain);
      setBusy(true);
      setErr("");
      try {
        const added: PreparedImage[] = [];
        for (const file of picked) {
          added.push(await prepareImage(file));
        }
        if (added.length > 0) {
          onChange([...images, ...added]);
        }
      } catch (e) {
        setErr(e instanceof Error ? e.message : String(e));
      } finally {
        setBusy(false);
        if (inputRef.current) inputRef.current.value = "";
      }
    },
    [busy, images, onChange],
  );

  const remove = async (preparedId: string) => {
    onChange(images.filter((x) => x.preparedId !== preparedId));
    try {
      await discardPrepared(preparedId);
    } catch {
      /* 暂存清理失败无碍 */
    }
  };

  const full = images.length >= FEEDBACK_MAX_IMAGES;

  return (
    <div className="fb2imgs">
      <input
        ref={inputRef}
        type="file"
        accept="image/jpeg,image/png,image/gif,image/webp,image/bmp"
        multiple
        style={{ display: "none" }}
        onChange={(e) => void handleFiles(e.target.files)}
      />
      <div className="fb2imgs-row">
        {images.map((img) => (
          <div className="fb2imgs-card" key={img.preparedId}>
            {img.preview ? (
              <img className="fb2imgs-thumb" src={img.preview} alt="" />
            ) : (
              <div className="fb2imgs-thumb ph">{img.fmt.toUpperCase()}</div>
            )}
            <div className="fb2imgs-meta">
              <span className="fb2imgs-shrink">
                {fmtSize(img.originalBytes)} → {fmtSize(img.finalBytes)}
              </span>
              <span className="fb2imgs-dim">
                {img.w}×{img.h}
              </span>
            </div>
            <button
              type="button"
              className="fb2imgs-x"
              onClick={() => void remove(img.preparedId)}
              title="移除"
            >
              <IcoX size={12} strokeWidth={2} />
            </button>
          </div>
        ))}
        {!full && (
          <button
            type="button"
            className="fb2imgs-add"
            onClick={() => inputRef.current?.click()}
            disabled={busy}
            title={busy ? "压缩中…" : "添加图片"}
          >
            <IcoImgPlus size={18} strokeWidth={1.7} aria-hidden="true" />
            <span>{busy ? "压缩中…" : "添加图片"}</span>
          </button>
        )}
      </div>
      {err && <p className="fb2imgs-err">{err}</p>}
    </div>
  );
}
