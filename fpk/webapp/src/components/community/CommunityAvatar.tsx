/* 社区头像组件：
   · 内置头像（preset:<key>）：全员可用，走本地静态 Fluent 3D 资源；
   · 自定义头像（a/...）：仅管理员（badge === "admin"）可用，走 fntvimg 本地缓存代理；
   · 未设置或图片加载失败时自动回退为首字母圆形。 */
import { useEffect, useState, type CSSProperties } from "react";
import { communityImageUrl, type CommunityRole } from "../../lib/community";
import { resolvePresetAvatarUrl } from "../../lib/presetAvatars";

export function CommunityAvatar({
  nick,
  badge,
  avatarKey,
  className,
  style,
}: {
  nick: string;
  badge?: CommunityRole;
  avatarKey?: string;
  className: string;
  style?: CSSProperties;
}) {
  const [broken, setBroken] = useState(false);
  const presetSrc = resolvePresetAvatarUrl(avatarKey);
  const customSrc =
    !presetSrc && badge === "admin" && avatarKey && avatarKey.startsWith("a/")
      ? communityImageUrl(avatarKey)
      : "";
  const src = presetSrc || customSrc;
  const isPreset = !!presetSrc;

  useEffect(() => {
    setBroken(false);
  }, [src]);

  const showImg = !!src && !broken;
  const letter = (nick || "?").slice(0, 1).toUpperCase() || "?";

  return (
    <span
      className={`${className}${showImg ? (isPreset ? " has-img is-preset" : " has-img") : ""}`}
      style={showImg ? undefined : style}
      aria-hidden="true"
    >
      {showImg ? (
        <img
          className={`cv2-ava-img${isPreset ? " is-preset" : ""}`}
          src={src}
          alt=""
          loading="lazy"
          draggable={false}
          onError={() => setBroken(true)}
        />
      ) : (
        letter
      )}
    </span>
  );
}
