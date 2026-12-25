// components/settings/danmuEngine/EngineLocalDanmuTab.tsx —— 本地弹幕上传、批量解析与剧集管理。
import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import {
  ChevronDown as IcoDown,
  ChevronRight as IcoRight,
  FilePenLine as IcoEdit,
  RefreshCw as IcoRefresh,
  Trash2 as IcoTrash,
  Upload as IcoUpload,
} from "@/components/icons";
import {
  deleteLocalDanmu,
  fetchLocalDanmuList,
  updateLocalDanmu,
  uploadLocalDanmuFile,
} from "../../../lib/builtinDanmu/api";
import { formatBytes, parseEpisodeFromFilename } from "../../../lib/builtinDanmu/logParser";
import type { LocalDanmuGroup, LocalDanmuResource } from "../../../lib/builtinDanmu/types";
import { showAppToast } from "../../../lib/metaApply";
import { SettingsGroup } from "../SettingsControls";

const TYPE_LABELS: Record<string, string> = {
  tv: "剧集",
  movie: "电影",
  ova: "OVA",
  special: "特别篇",
};

interface BatchUploadItem {
  file: File;
  episode: string;
  status: string;
}

export function EngineLocalDanmuTab({
  canEdit,
  running,
}: {
  canEdit: boolean;
  running: boolean;
}) {
  const currentYear = new Date().getFullYear();
  const [groups, setGroups] = useState<LocalDanmuGroup[]>([]);
  const [loading, setLoading] = useState(false);
  const [search, setSearch] = useState("");
  const [expanded, setExpanded] = useState<Record<string, boolean>>({});

  // 上传表单
  const fileInputRef = useRef<HTMLInputElement | null>(null);
  const [selectedFiles, setSelectedFiles] = useState<BatchUploadItem[]>([]);
  const [title, setTitle] = useState("");
  const [year, setYear] = useState(String(currentYear));
  const [mediaType, setMediaType] = useState<"tv" | "movie" | "ova" | "special">("tv");
  const [season, setSeason] = useState("1");
  const [episode, setEpisode] = useState("1");
  const [uploading, setUploading] = useState(false);

  // 编辑态
  const [editTarget, setEditTarget] = useState<
    | { scope: "group"; group: LocalDanmuGroup }
    | { scope: "resource"; resource: LocalDanmuResource }
    | null
  >(null);
  const [editForm, setEditForm] = useState({
    title: "",
    year: "",
    type: "tv",
    season: "1",
    episode: "",
    filename: "",
  });
  const [editBusy, setEditBusy] = useState(false);

  const loadList = useCallback(async () => {
    if (!running) return;
    setLoading(true);
    try {
      const res = await fetchLocalDanmuList();
      setGroups(Array.isArray(res.groups) ? res.groups : []);
    } catch (e) {
      showAppToast(`加载本地弹幕失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setLoading(false);
    }
  }, [running]);

  useEffect(() => {
    void loadList();
  }, [loadList]);

  const handleTypeChange = (next: "tv" | "movie" | "ova" | "special") => {
    setMediaType(next);
    if (next === "movie") {
      setSeason("");
      setEpisode("");
    } else if (next === "ova" || next === "special") {
      if (!season || season === "1") setSeason("0");
      if (!episode) setEpisode("1");
    } else {
      if (!season || season === "0") setSeason("1");
      if (!episode) setEpisode("1");
    }
  };

  const handleFilesSelected = (fileList: FileList | null) => {
    if (!fileList || fileList.length === 0) {
      setSelectedFiles([]);
      return;
    }
    const sorted = Array.from(fileList).sort((a, b) =>
      a.name.localeCompare(b.name, "zh-CN", { numeric: true, sensitivity: "base" }),
    );
    setSelectedFiles(
      sorted.map((file) => {
        const ep = parseEpisodeFromFilename(file.name);
        return {
          file,
          episode: ep === null ? "" : String(ep),
          status: ep === null ? "待填集数" : "待上传",
        };
      }),
    );
  };

  const handleUpload = async () => {
    if (!canEdit || uploading) return;
    if (selectedFiles.length === 0) {
      showAppToast("请先选择弹幕文件");
      return;
    }
    const cleanTitle = title.trim();
    if (!cleanTitle) {
      showAppToast("请填写作品标题");
      return;
    }
    const y = Number(year);
    if (!/^\d{4}$/.test(year) || y < 1900 || y > currentYear) {
      showAppToast(`年份需在 1900 至 ${currentYear} 之间`);
      return;
    }

    const isBatch = selectedFiles.length > 1;
    if (isBatch) {
      if (mediaType !== "tv") {
        showAppToast("批量导入仅适用于剧集类型");
        return;
      }
      const usedEps = new Set<string>();
      for (const item of selectedFiles) {
        const epVal = item.episode.trim();
        if (!epVal || !/^[1-9]\d*$/.test(epVal)) {
          showAppToast(`请为「${item.file.name}」填写有效集数`);
          return;
        }
        if (usedEps.has(epVal)) {
          showAppToast(`批量列表中存在重复集数：第 ${epVal} 集`);
          return;
        }
        usedEps.add(epVal);
      }
    }

    setUploading(true);
    let okCount = 0;
    const nextItems = [...selectedFiles];
    try {
      for (let i = 0; i < nextItems.length; i++) {
        const item = nextItems[i];
        nextItems[i] = { ...item, status: "上传解析中…" };
        setSelectedFiles([...nextItems]);
        try {
          await uploadLocalDanmuFile({
            file: item.file,
            title: cleanTitle,
            year,
            type: mediaType,
            season: season.trim(),
            episode: isBatch ? item.episode.trim() : episode.trim(),
          });
          nextItems[i] = { ...item, status: "已解析" };
          okCount++;
        } catch (e) {
          nextItems[i] = {
            ...item,
            status: `失败：${e instanceof Error ? e.message : String(e)}`,
          };
        }
        setSelectedFiles([...nextItems]);
      }
      await loadList();
      if (okCount === nextItems.length) {
        showAppToast(`成功上传并解析 ${okCount} 个弹幕文件`);
        setSelectedFiles([]);
        if (fileInputRef.current) fileInputRef.current.value = "";
      } else {
        showAppToast(`上传完成：成功 ${okCount} 个，失败 ${nextItems.length - okCount} 个`);
      }
    } finally {
      setUploading(false);
    }
  };

  const prepareReupload = (res: LocalDanmuResource) => {
    setTitle(res.title || "");
    setYear(res.year ? String(res.year) : String(currentYear));
    setMediaType((res.type as "tv" | "movie" | "ova" | "special") || "tv");
    setSeason(res.season == null ? "" : String(res.season));
    setEpisode(res.episode == null ? "" : String(res.episode));
    setSelectedFiles([]);
    if (fileInputRef.current) {
      fileInputRef.current.value = "";
      fileInputRef.current.click();
    }
    showAppToast(`已回填「${res.title}」信息，选择文件后上传即可覆盖`);
  };

  const openEditGroup = (group: LocalDanmuGroup) => {
    setEditTarget({ scope: "group", group });
    setEditForm({
      title: group.title || "",
      year: group.year == null ? "" : String(group.year),
      type: group.type || "tv",
      season: group.season == null ? "" : String(group.season),
      episode: "",
      filename: "",
    });
  };

  const openEditResource = (resource: LocalDanmuResource) => {
    setEditTarget({ scope: "resource", resource });
    setEditForm({
      title: resource.title || "",
      year: resource.year == null ? "" : String(resource.year),
      type: resource.type || "tv",
      season: resource.season == null ? "" : String(resource.season),
      episode: resource.episode == null ? "" : String(resource.episode),
      filename: resource.filename || "",
    });
  };

  const submitEdit = async () => {
    if (!editTarget || editBusy) return;
    setEditBusy(true);
    try {
      if (editTarget.scope === "group") {
        const key = editTarget.group.episodes[0]?.resourceKey;
        if (!key) return;
        await updateLocalDanmu(key, {
          scope: "group",
          title: editForm.title.trim(),
          year: editForm.year.trim(),
          type: editForm.type,
          season: editForm.season.trim(),
        });
      } else {
        await updateLocalDanmu(editTarget.resource.resourceKey, {
          scope: "resource",
          episode: editForm.episode.trim(),
          filename: editForm.filename.trim(),
        });
      }
      setEditTarget(null);
      await loadList();
      showAppToast("已更新本地弹幕信息");
    } catch (e) {
      showAppToast(`更新失败：${e instanceof Error ? e.message : String(e)}`);
    } finally {
      setEditBusy(false);
    }
  };

  const handleDeleteResource = async (key: string) => {
    if (!canEdit) return;
    try {
      await deleteLocalDanmu(key);
      await loadList();
      showAppToast("已删除弹幕文件");
    } catch (e) {
      showAppToast(`删除失败：${e instanceof Error ? e.message : String(e)}`);
    }
  };

  const handleDeleteGroup = async (group: LocalDanmuGroup) => {
    if (!canEdit) return;
    try {
      for (const ep of group.episodes) {
        await deleteLocalDanmu(ep.resourceKey);
      }
      await loadList();
      showAppToast(`已删除「${group.title}」全部 ${group.episodes.length} 个文件`);
    } catch (e) {
      showAppToast(`删除失败：${e instanceof Error ? e.message : String(e)}`);
    }
  };

  const filteredGroups = useMemo(() => {
    const q = search.trim().toLowerCase();
    if (!q) return groups;
    return groups.filter((g) => g.title.toLowerCase().includes(q));
  }, [groups, search]);

  if (!running) {
    return (
      <div className="dme-empty-card">
        内置弹幕引擎当前未运行，请先开启引擎后再管理本地弹幕库
      </div>
    );
  }

  return (
    <div className="dme-tab-pane">
      {canEdit && (
        <SettingsGroup title="上传并解析本地弹幕">
          <div className="spg-row is-block">
            <div className="spg-input-row">
              <input
                ref={fileInputRef}
                type="file"
                multiple
                accept=".xml,.json,.ass,.ssa,.pb,.binpb,.protobuf,.so,.db,.sqlite,.csv,.txt"
                className="dme-file-input"
                onChange={(e) => handleFilesSelected(e.target.files)}
              />
              <button
                type="button"
                className="spg-btn is-primary"
                disabled={uploading || selectedFiles.length === 0}
                onClick={() => void handleUpload()}
              >
                <IcoUpload size={13} />
                <span>
                  {uploading
                    ? "解析中…"
                    : selectedFiles.length > 1
                      ? `批量上传（${selectedFiles.length} 个）`
                      : "上传并解析"}
                </span>
              </button>
            </div>

            <div className="dme-form-grid">
              <div className="dme-form-cell is-wide">
                <label className="dme-sub-label">作品标题 *</label>
                <input
                  type="text"
                  className="spg-input"
                  value={title}
                  onChange={(e) => setTitle(e.target.value)}
                  placeholder="电视剧或影片名称"
                />
              </div>
              <div className="dme-form-cell">
                <label className="dme-sub-label">年份 *</label>
                <input
                  type="number"
                  className="spg-input"
                  min={1900}
                  max={currentYear}
                  value={year}
                  onChange={(e) => setYear(e.target.value)}
                />
              </div>
              <div className="dme-form-cell">
                <label className="dme-sub-label">类型 *</label>
                <select
                  className="spg-input"
                  value={mediaType}
                  onChange={(e) =>
                    handleTypeChange(e.target.value as "tv" | "movie" | "ova" | "special")
                  }
                >
                  <option value="tv">剧集 (tv)</option>
                  <option value="movie">电影 (movie)</option>
                  <option value="ova">OVA (ova)</option>
                  <option value="special">特别篇 (special)</option>
                </select>
              </div>
              <div className="dme-form-cell">
                <label className="dme-sub-label">
                  {mediaType === "movie" ? "季（可选）" : "季"}
                </label>
                <input
                  type="number"
                  className="spg-input"
                  min={0}
                  value={season}
                  placeholder={mediaType === "movie" ? "留空" : "1"}
                  onChange={(e) => setSeason(e.target.value)}
                />
              </div>
              {selectedFiles.length <= 1 && (
                <div className="dme-form-cell">
                  <label className="dme-sub-label">
                    {mediaType === "movie" ? "集（可选）" : "集"}
                  </label>
                  <input
                    type="number"
                    className="spg-input"
                    min={1}
                    value={episode}
                    placeholder={mediaType === "movie" ? "留空" : "1"}
                    onChange={(e) => setEpisode(e.target.value)}
                  />
                </div>
              )}
            </div>

            {selectedFiles.length > 1 && (
              <div className="spg-subpanel">
                <div className="dme-sub-label">
                  批量队列（已自动识别集数，可按需微调，支持 XML/JSON/ASS/PB 等格式，单文件上限 10 MB）
                </div>
                <div className="dme-list-stack">
                  {selectedFiles.map((item, idx) => (
                    <div className="dme-item-row" key={`${item.file.name}-${idx}`}>
                      <div className="dme-item-main">
                        <div className="dme-item-title">{item.file.name}</div>
                        <div className="dme-item-sub">
                          {formatBytes(item.file.size)} / {item.status}
                        </div>
                      </div>
                      <input
                        type="number"
                        min={1}
                        className="spg-input dme-num-input"
                        value={item.episode}
                        placeholder="集数"
                        onChange={(e) => {
                          const v = e.target.value;
                          setSelectedFiles((prev) =>
                            prev.map((x, i) => (i === idx ? { ...x, episode: v } : x)),
                          );
                        }}
                      />
                    </div>
                  ))}
                </div>
              </div>
            )}
          </div>
        </SettingsGroup>
      )}

      <SettingsGroup
        title={`已导入本地弹幕（${groups.length} 部）`}
        action={
          <button
            type="button"
            className="spg-btn"
            disabled={loading}
            onClick={() => void loadList()}
          >
            <IcoRefresh size={13} />
            <span>刷新</span>
          </button>
        }
      >
        <div className="spg-row is-block">
          <input
            type="search"
            className="spg-input"
            value={search}
            onChange={(e) => setSearch(e.target.value)}
            placeholder="搜索已导入作品标题（在数据源顺序中启用 local 即可参与匹配）"
          />

          {filteredGroups.length === 0 ? (
            <div className="dme-empty-hint">{loading ? "加载中…" : "暂无已导入本地弹幕"}</div>
          ) : (
            <div className="dme-list-stack">
              {filteredGroups.map((g) => {
                const open = !!expanded[g.groupKey];
                const seasonText =
                  g.season === 0
                    ? "S00"
                    : g.type === "movie" && g.season === 1
                      ? ""
                      : g.season != null
                        ? `第 ${g.season} 季`
                        : "";
                return (
                  <div className="dme-collapse-card" key={g.groupKey}>
                    <div className="dme-collapse-head">
                      <button
                        type="button"
                        className="dme-collapse-toggle"
                        onClick={() =>
                          setExpanded((prev) => ({ ...prev, [g.groupKey]: !prev[g.groupKey] }))
                        }
                      >
                        {open ? <IcoDown size={15} /> : <IcoRight size={15} />}
                        <span className="dme-item-title">{g.title}</span>
                        <span className="dme-badge">
                          {[g.year, TYPE_LABELS[g.type] || g.type, seasonText]
                            .filter(Boolean)
                            .join(" ")}
                        </span>
                        <span className="dme-sub-label">
                          {g.episodeCount} 集 / {Number(g.count || 0).toLocaleString()} 条弹幕
                        </span>
                      </button>
                      {canEdit && (
                        <div className="spg-inline-group">
                          <button
                            type="button"
                            className="spg-btn"
                            onClick={() => openEditGroup(g)}
                          >
                            <IcoEdit size={13} />
                            <span>编辑</span>
                          </button>
                          <button
                            type="button"
                            className="spg-btn is-danger"
                            onClick={() => void handleDeleteGroup(g)}
                          >
                            <IcoTrash size={13} />
                          </button>
                        </div>
                      )}
                    </div>

                    {open && (
                      <div className="dme-collapse-body">
                        {g.episodes.map((ep) => (
                          <div className="dme-item-row" key={ep.resourceKey}>
                            <div className="dme-item-main">
                              <div className="dme-item-title">
                                {ep.episode == null
                                  ? g.type === "movie"
                                    ? "正片"
                                    : "全集"
                                  : `第 ${ep.episode} 集`}
                                <span className="dme-env-tag">{ep.filename}</span>
                              </div>
                              <div className="dme-item-sub">
                                {Number(ep.count || 0).toLocaleString()} 条弹幕 /{" "}
                                {formatBytes(ep.size)} /{" "}
                                {ep.status === "ready"
                                  ? "已解析"
                                  : ep.status === "failed"
                                    ? "解析失败"
                                    : "待解析"}
                              </div>
                            </div>
                            {canEdit && (
                              <div className="spg-inline-group">
                                <button
                                  type="button"
                                  className="spg-btn"
                                  onClick={() => prepareReupload(ep)}
                                >
                                  重新上传
                                </button>
                                <button
                                  type="button"
                                  className="spg-btn"
                                  onClick={() => openEditResource(ep)}
                                >
                                  编辑
                                </button>
                                <button
                                  type="button"
                                  className="spg-btn is-danger"
                                  onClick={() => void handleDeleteResource(ep.resourceKey)}
                                >
                                  <IcoTrash size={13} />
                                </button>
                              </div>
                            )}
                          </div>
                        ))}
                      </div>
                    )}
                  </div>
                );
              })}
            </div>
          )}

          {editTarget && (
            <div className="spg-subpanel">
              <div className="dme-field-title">
                {editTarget.scope === "group" ? "编辑剧集元数据" : "编辑分集信息"}
              </div>
              {editTarget.scope === "group" ? (
                <div className="dme-form-grid">
                  <div className="dme-form-cell is-wide">
                    <label className="dme-sub-label">标题</label>
                    <input
                      type="text"
                      className="spg-input"
                      value={editForm.title}
                      onChange={(e) => setEditForm((p) => ({ ...p, title: e.target.value }))}
                    />
                  </div>
                  <div className="dme-form-cell">
                    <label className="dme-sub-label">年份</label>
                    <input
                      type="number"
                      className="spg-input"
                      value={editForm.year}
                      onChange={(e) => setEditForm((p) => ({ ...p, year: e.target.value }))}
                    />
                  </div>
                  <div className="dme-form-cell">
                    <label className="dme-sub-label">类型</label>
                    <select
                      className="spg-input"
                      value={editForm.type}
                      onChange={(e) => setEditForm((p) => ({ ...p, type: e.target.value }))}
                    >
                      <option value="tv">tv</option>
                      <option value="movie">movie</option>
                      <option value="ova">ova</option>
                      <option value="special">special</option>
                    </select>
                  </div>
                  <div className="dme-form-cell">
                    <label className="dme-sub-label">季</label>
                    <input
                      type="number"
                      className="spg-input"
                      value={editForm.season}
                      onChange={(e) => setEditForm((p) => ({ ...p, season: e.target.value }))}
                    />
                  </div>
                </div>
              ) : (
                <div className="dme-form-grid">
                  <div className="dme-form-cell">
                    <label className="dme-sub-label">集数</label>
                    <input
                      type="number"
                      min={1}
                      className="spg-input"
                      value={editForm.episode}
                      onChange={(e) => setEditForm((p) => ({ ...p, episode: e.target.value }))}
                    />
                  </div>
                  <div className="dme-form-cell is-wide">
                    <label className="dme-sub-label">显示文件名</label>
                    <input
                      type="text"
                      className="spg-input"
                      value={editForm.filename}
                      onChange={(e) => setEditForm((p) => ({ ...p, filename: e.target.value }))}
                    />
                  </div>
                </div>
              )}
              <div className="spg-inline-group">
                <button
                  type="button"
                  className="spg-btn is-primary"
                  disabled={editBusy}
                  onClick={() => void submitEdit()}
                >
                  {editBusy ? "保存中…" : "保存"}
                </button>
                <button
                  type="button"
                  className="spg-btn"
                  disabled={editBusy}
                  onClick={() => setEditTarget(null)}
                >
                  取消
                </button>
              </div>
            </div>
          )}
        </div>
      </SettingsGroup>
    </div>
  );
}
