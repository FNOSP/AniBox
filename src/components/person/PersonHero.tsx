/* 新版影院演职人员页 · 首屏（对齐 PolarisHero 版式语言）：
 * 左：2:3 竖版肖像头像卡；右：渐变大姓名 / 原名 / 职业与生平元信息 / 作品统计 / 折叠简介。 */
import { useEffect, useRef, useState } from "react";
import { ChevronDown as IcoChevronDownL } from "@/components/icons";
import type { PersonInfo } from "../../types";
import { DEPARTMENT_CN, GENDER_CN, formatLifespan } from "./personModel";

/** 简介溢出检测（与 PolarisHero 同口径：仅在真正超出折叠行数时展示展开圆钮）。 */
function useOverflowCheck(text: string) {
  const ref = useRef<HTMLParagraphElement | null>(null);
  const [overflow, setOverflow] = useState(false);
  useEffect(() => {
    const el = ref.current;
    if (!el) return;
    const check = () => setOverflow(el.scrollHeight - el.clientHeight > 2);
    check();
    const ro = new ResizeObserver(check);
    ro.observe(el);
    return () => ro.disconnect();
  }, [text]);
  return { ref, overflow };
}

export function PersonHero({
  info,
  displayName,
  avatar,
  inLibraryCount,
  moreWorksCount,
  totalCount,
  stockReady,
}: {
  info: PersonInfo;
  displayName: string;
  avatar: string;
  inLibraryCount: number;
  moreWorksCount: number;
  totalCount: number;
  stockReady: boolean;
}) {
  const [bioOpen, setBioOpen] = useState(false);
  const [avatarFailed, setAvatarFailed] = useState(false);
  const bio = (info.biography || info.summary || "").trim();
  const { ref: bioRef, overflow: bioOverflow } = useOverflowCheck(bio);

  useEffect(() => {
    setBioOpen(false);
    setAvatarFailed(false);
  }, [info.source, info.id, avatar]);

  const roleLabels: string[] = [];
  if (info.knownFor) roleLabels.push(DEPARTMENT_CN[info.knownFor] || info.knownFor);
  if (info.career?.length) {
    for (const c of info.career.slice(0, 3)) {
      if (c && !roleLabels.includes(c)) roleLabels.push(c);
    }
  }
  const roleText = roleLabels.join(" / ");
  const genderText = info.gender ? GENDER_CN[info.gender] || "" : "";
  const lifespanText = formatLifespan(info.birthday, info.deathday);
  const placeText = String(info.placeOfBirth ?? "").trim();
  const bloodText = String(info.bloodType ?? "").trim();
  const origName =
    info.originalName && info.originalName !== displayName
      ? info.originalName
      : info.alsoKnownAs?.find((a) => a !== displayName) || "";

  const metaItems: string[] = [];
  if (roleText) metaItems.push(roleText);
  if (genderText) metaItems.push(genderText);
  if (lifespanText) metaItems.push(lifespanText);
  if (placeText) metaItems.push(placeText);
  if (bloodText) metaItems.push(`${bloodText} 型`);

  return (
    <section className="pdt-hero pp-hero">
      <div className="pdt-hero-lockup pp-hero-lockup">
        <div className="pp-portrait-wrap">
          {avatar && !avatarFailed ? (
            <img
              className="pp-portrait-img"
              src={avatar}
              alt={displayName || "演职人员头像"}
              draggable={false}
              onError={() => setAvatarFailed(true)}
            />
          ) : (
            <span className="pp-portrait-fb" aria-hidden="true">
              {String(displayName || "?").slice(0, 1)}
            </span>
          )}
        </div>

        <div className="pdt-hero-info pp-hero-info">
          <div className="pp-title-row">
            <h1 className="pdt-title pp-title">{displayName || "未知人物"}</h1>
          </div>
          {origName && <div className="pdt-original pp-original">{origName}</div>}

          <div className="pdt-meta pp-meta">
            <span className={`pp-src-pill${info.source === "bgm" ? " is-bgm" : ""}`}>
              {info.source === "bgm" ? "Bangumi" : "TMDB"}
            </span>
            {metaItems.map((item, idx) => (
              <span className="pdt-meta-item pp-meta-item" key={`${item}-${idx}`}>
                {item}
              </span>
            ))}
          </div>

          <div className="pp-stat-row" aria-label="参演作品统计">
            {stockReady && (
              <span className="pp-stat-pill is-library">
                库内已有 <b>{inLibraryCount}</b> 部
              </span>
            )}
            <span className="pp-stat-pill">
              {stockReady ? "更多参演" : "全部作品"}{" "}
              <b>{stockReady ? moreWorksCount : totalCount}</b> 部
            </span>
          </div>

          {bio && (
            <div className="pdt-overview-wrap pp-overview-wrap">
              <p ref={bioRef} className={`pdt-overview pp-overview${bioOpen ? " expanded" : ""}`}>
                {bio}
              </p>
              {bioOverflow && (
                <button
                  type="button"
                  className={`pdt-overview-toggle${bioOpen ? " expanded" : ""}`}
                  onClick={() => setBioOpen((v) => !v)}
                  title={bioOpen ? "收起简介" : "展开简介"}
                  aria-label={bioOpen ? "收起简介" : "展开简介"}
                  aria-expanded={bioOpen}
                >
                  <IcoChevronDownL size={12} strokeWidth={3} />
                </button>
              )}
            </div>
          )}
        </div>
      </div>
    </section>
  );
}
