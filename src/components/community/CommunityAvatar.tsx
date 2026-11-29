/* 社区头像组件：
   · 仅管理员（badge === "admin"）且设置了自定义 avatarKey 时展示图片（经 fntvimg 本地缓存代理）；
   · 普通用户及未设置头像的管理员保持首字母圆形样式；图片加载失败自动回退首字母。 */
import { useEffect, useState, type CSSProperties } from "react";
import { communityImageUrl, type CommunityRole } from "../../lib/community";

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
  const src = badge === "admin" && avatarKey ? communityImageUrl(avatarKey) : "";

  useEffect(() => {
    setBroken(false);
  }, [src]);

  const showImg = !!src && !broken;
  const letter = (nick || "?").slice(0, 1).toUpperCase() || "?";

  return (
    <span
      className={`${className}${showImg ? " has-img" : ""}`}
      style={showImg ? undefined : style}
      aria-hidden="true"
    >
      {showImg ? (
        <img
          className="cv2-ava-img"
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
