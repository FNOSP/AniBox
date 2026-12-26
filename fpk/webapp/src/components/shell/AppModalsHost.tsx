// components/shell/AppModalsHost.tsx —— 应用全局弹层宿主（独立隔离 + React.lazy 按需加载）。
// 职责：托管设置中心、免责声明、更新弹窗、反馈面板、赞助弹窗与海报卡片元数据/删除弹层，
// 避免这些重型组件打进首屏包或随局部状态连带影响主视图。

import { Suspense, lazy } from "react";
import type { GatewayIdentity } from "./LoginGate";
import type { SettingsTabKey } from "../../pages/SettingsPage";
import type { WebUpdateResult } from "../../lib/webUpdate";
import type { MetaTarget } from "../detail/MetaEditModal";
import type { DeleteMediaTarget } from "../common/DeleteMediaModal";
import type { FeedbackUnreadApi } from "../../hooks/useFeedbackUnread";
import type { AppSettings, MediaItem } from "../../types";
import type { WebView } from "../../App";

const SettingsPage = lazy(() =>
  import("../../pages/SettingsPage").then((m) => ({ default: m.SettingsPage })),
);
const DisclaimerModal = lazy(() =>
  import("../disclaimer/DisclaimerModal").then((m) => ({ default: m.DisclaimerModal })),
);
const WebUpdateModal = lazy(() =>
  import("../update/WebUpdateModal").then((m) => ({ default: m.WebUpdateModal })),
);
const FeedbackPanel = lazy(() =>
  import("../feedback/FeedbackPanel").then((m) => ({ default: m.FeedbackPanel })),
);
const SponsorModal = lazy(() =>
  import("../sponsor/SponsorModal").then((m) => ({ default: m.SponsorModal })),
);
const MetaEditModal = lazy(() =>
  import("../detail/MetaEditModal").then((m) => ({ default: m.MetaEditModal })),
);
const RefreshMetaModal = lazy(() =>
  import("../common/CardActionModals").then((m) => ({ default: m.RefreshMetaModal })),
);
const UnscrapConfirmModal = lazy(() =>
  import("../common/CardActionModals").then((m) => ({ default: m.UnscrapConfirmModal })),
);
const DeleteMediaModal = lazy(() =>
  import("../common/DeleteMediaModal").then((m) => ({ default: m.DeleteMediaModal })),
);

export function AppModalsHost({
  view,
  theme,
  onChangeTheme,
  settings,
  patchSettings,
  gatewayUser,
  mediaUsername,
  onLogout,
  settingsOpen,
  settingsMounted,
  settingsClosing,
  settingsInitialTab,
  onCloseSettings,
  onOpenSmartSkip,
  disclaimerOpen,
  onDisclaimerAgree,
  onDisclaimerExit,
  webUpdateInfo,
  onCloseWebUpdate,
  feedbackOpen,
  onCloseFeedback,
  fbUnread,
  sponsorOpen,
  onCloseSponsor,
  posterMetaTarget,
  onClosePosterMeta,
  refreshMetaItem,
  onCloseRefreshMeta,
  unscrapTarget,
  onCloseUnscrap,
  deleteTarget,
  onCloseDelete,
  onMutated,
}: {
  view: WebView;
  theme: "light" | "dark";
  onChangeTheme: (next: "light" | "dark") => void;
  settings: AppSettings;
  patchSettings: (patch: Partial<AppSettings>) => Promise<void>;
  gatewayUser: GatewayIdentity | null;
  mediaUsername: string;
  onLogout: () => void;
  settingsOpen: boolean;
  settingsMounted: boolean;
  settingsClosing: boolean;
  settingsInitialTab?: SettingsTabKey;
  onCloseSettings: () => void;
  onOpenSmartSkip: () => void;
  disclaimerOpen: boolean;
  onDisclaimerAgree: () => void;
  onDisclaimerExit: () => void;
  webUpdateInfo: WebUpdateResult | null;
  onCloseWebUpdate: () => void;
  feedbackOpen: boolean;
  onCloseFeedback: () => void;
  fbUnread: FeedbackUnreadApi;
  sponsorOpen: boolean;
  onCloseSponsor: () => void;
  posterMetaTarget: MetaTarget | null;
  onClosePosterMeta: () => void;
  refreshMetaItem: MediaItem | null;
  onCloseRefreshMeta: () => void;
  unscrapTarget: MediaItem | null;
  onCloseUnscrap: () => void;
  deleteTarget: DeleteMediaTarget | null;
  onCloseDelete: () => void;
  onMutated: () => void;
}) {
  return (
    <Suspense fallback={null}>
      {(settingsOpen || settingsMounted) && (
        <SettingsPage
          theme={theme}
          onChangeTheme={onChangeTheme}
          settings={settings}
          patchSettings={patchSettings}
          gatewayUser={gatewayUser}
          mediaUsername={mediaUsername}
          onLogout={onLogout}
          onBack={onCloseSettings}
          initialTab={settingsInitialTab}
          closing={settingsClosing || !settingsOpen}
          onOpenSmartSkip={onOpenSmartSkip}
        />
      )}
      {disclaimerOpen && (
        <DisclaimerModal
          variant="first"
          onAgree={onDisclaimerAgree}
          onExit={onDisclaimerExit}
          onClose={onDisclaimerAgree}
        />
      )}
      {!disclaimerOpen && webUpdateInfo && (
        <WebUpdateModal info={webUpdateInfo} onClose={onCloseWebUpdate} />
      )}
      {feedbackOpen && (
        <FeedbackPanel
          onClose={onCloseFeedback}
          page={view}
          items={fbUnread.items}
          listErr={fbUnread.listErr}
          refreshList={fbUnread.refresh}
          unread={fbUnread.unread}
          onTicketRead={fbUnread.markTicketRead}
        />
      )}
      {sponsorOpen && <SponsorModal onClose={onCloseSponsor} />}
      {posterMetaTarget && (
        <MetaEditModal
          target={posterMetaTarget}
          onClose={onClosePosterMeta}
          onDone={() => {
            onClosePosterMeta();
            onMutated();
          }}
        />
      )}
      {refreshMetaItem && (
        <RefreshMetaModal
          item={refreshMetaItem}
          onClose={onCloseRefreshMeta}
          onDone={() => {
            onCloseRefreshMeta();
            onMutated();
          }}
        />
      )}
      {unscrapTarget && (
        <UnscrapConfirmModal
          item={unscrapTarget}
          onClose={onCloseUnscrap}
          onDone={() => {
            onCloseUnscrap();
            onMutated();
          }}
        />
      )}
      {deleteTarget && (
        <DeleteMediaModal
          target={deleteTarget}
          onClose={onCloseDelete}
          onDeleted={() => {
            onCloseDelete();
            onMutated();
          }}
        />
      )}
    </Suspense>
  );
}
